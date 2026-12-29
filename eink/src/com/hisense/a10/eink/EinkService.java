/*
 * Hisense A10 (HNR667N) e-ink service.
 *
 * Runs inside system_server (started via config_deviceSpecificSystemServices),
 * because the stock vendor SELinux policy lets system_server write the e-ink and
 * front-light sysfs nodes. Behaviour mirrors what was observed on the stock
 * system:
 *
 *  - Hisense's composer only notices new frames when SurfaceFlinger composes on
 *    the GPU, so client composition is forced at boot (SurfaceFlinger 1008,
 *    the same call as the developer option "Disable HW overlays").
 *  - The e-ink refresh mode (1 balanced, 3 clear, 6 smooth, 9 speed) is written
 *    to epd_display_mode; the composer picks it up via a kernel uevent.
 *  - The front light has two channels (aw99703-bl-1 warm, -bl-2 cold, 0..2047).
 *    The system brightness is split with Hisense's 36-step warm/cold tables.
 *  - Animations are switched off once, on first boot (stock does the same).
 *
 *  - Per-app refresh modes: the mode follows the app in front (like Hisense's
 *    "Application Display Mode"); the side button (KeyHandler) cycles it.
 *  - Lock screen: an image (clock, notifications, picture) pushed to the panel through
 *    the composer's bitmap mode when the display goes off (LockScreen, replaces AOD).
 *
 * Settings (adb shell settings put system <key> <value>):
 *   hisense_eink_mode       1 | 3 | 6 | 9      default mode (default 1 = Balanced; set in
 *                                              Settings > Display > E-ink)
 *   hisense_eink_app_modes  pkg:mode,pkg:mode  per-app modes (written by the side button)
 *   hisense_light_warmth    1..36              (default 1 = coldest)
 *   hisense_light_off       0 | 1              front light off (panel "Off" button)
 *   hisense_eink_clear      any new value      full refresh (panel "Refresh screen")
 *   hisense_back_screen     0 | 1              colour screen active (switching, like stock:
 *                                              powers the LT7911C bridge, e-ink front light
 *                                              off; back to 0 when detached and at boot)
 *   hisense_eink_app_enhance pkg,pkg           apps with "display effect enhancement"
 *                                              (0x200000 flag, Balanced/Smooth only)
 *   hisense_eink_clear_on_switch 0 | 1         full refresh 0.5 s after another app comes to
 *                                              the front, at most every 6 s (stock; default 0)
 *   hisense_call_light      0 | 1              front light at 10 % while a call rings or is
 *                                              active and the light is off (stock; default 1)
 *   hisense_eink_auto_smooth 0 | 1             Smooth instead of Clear/Balanced while a camera
 *                                              is in use or a video plays (stock; default 1)
 *   hisense_light_night     0 | 1              warmer front light at night (default 0)
 *   hisense_light_night_warmth 1..36           warmth at night (default 30; the user's own
 *                                              warmth wins if it is warmer)
 *   hisense_light_night_start / _end  minutes after midnight (default 1260 = 21:00, 420 = 07:00)
 *   hisense_light_lux_off   0 | lux            front light off while
 *                                              the room is brighter than this (default 0 = never)
 *   hisense_light_early     0 | 1              light on at the wake-up already, not only when
 *                                              the display is on (default 1; adb only)
 *   More speed switches (hisense_lock_early, ...): see LockScreen.
 *
 * The settings are the owner's (user 0), device-wide; only their changes are observed.
 */

package com.hisense.a10.eink;

import android.app.ActivityManager;
import android.app.ActivityTaskManager;
import android.app.TaskStackListener;
import android.app.AlarmManager;
import android.app.UiModeManager;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.biometrics.AuthenticationStateListener;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricSourceType;
import android.hardware.biometrics.events.AuthenticationAcquiredInfo;
import android.hardware.biometrics.events.AuthenticationErrorInfo;
import android.hardware.biometrics.events.AuthenticationFailedInfo;
import android.hardware.biometrics.events.AuthenticationHelpInfo;
import android.hardware.biometrics.events.AuthenticationStartedInfo;
import android.hardware.biometrics.events.AuthenticationStoppedInfo;
import android.hardware.biometrics.events.AuthenticationSucceededInfo;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.UEventObserver;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;
import android.view.Display;

import com.android.server.LocalServices;
import com.android.server.SystemService;
import com.android.server.wm.ActivityTaskManagerInternal;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class EinkService extends SystemService {
    private static final String TAG = "HisenseEink";

    private static final String EPD_DIR = "/sys/devices/platform/soc/soc:qcom,dsi-display-primary/";
    private static final String EPD_DISPLAY_MODE = EPD_DIR + "epd_display_mode";
    private static final String LIGHT_WARM = "/sys/class/leds/aw99703-bl-1/brightness";
    private static final String LIGHT_COLD = "/sys/class/leds/aw99703-bl-2/brightness";
    private static final int LIGHT_MAX = 2047;

    private static final String KEY_MODE = "hisense_eink_mode";
    private static final String KEY_WARMTH = "hisense_light_warmth";
    private static final String KEY_INITIALIZED = "hisense_eink_initialized";
    private static final String KEY_UWB_DEFAULT_OFF = "hisense_uwb_default_off";
    private static final String KEY_APP_MODES = "hisense_eink_app_modes";
    private static final String EPD_FORCE_CLEAR = EPD_DIR + "epd_force_clear";
    private static final int[] MODE_CYCLE = {3, 1, 6, 9};
    private static final String KEY_BACK_SCREEN = "hisense_back_screen";
    private static final String KEY_LIGHT_OFF = "hisense_light_off";
    private static final String KEY_APP_ENHANCE = "hisense_eink_app_enhance";
    private static final int ENHANCE_FLAG = 0x200000;
    private static final String KEY_CLEAR_ON_SWITCH = "hisense_eink_clear_on_switch";
    private static final String KEY_CALL_LIGHT = "hisense_call_light";
    private static final String KEY_AUTO_SMOOTH = "hisense_eink_auto_smooth";
    private static final String KEY_NIGHT_LIGHT = "hisense_light_night";
    private static final String KEY_NIGHT_WARMTH = "hisense_light_night_warmth";
    private static final String KEY_NIGHT_START = "hisense_light_night_start";
    private static final String KEY_NIGHT_END = "hisense_light_night_end";
    private static final String KEY_LUX_OFF = "hisense_light_lux_off";
    private static final String KEY_LIGHT_EARLY = "hisense_light_early";
    /** Early light: off again if the display is not on by then (it normally needs < 2 s). */
    private static final long EARLY_LIGHT_MAX_MS = 3000;
    private static final int NIGHT_WARMTH_DEFAULT = 30;
    private static final int NIGHT_START_DEFAULT = 21 * 60;
    private static final int NIGHT_END_DEFAULT = 7 * 60;
    /** Camera in use this long before Smooth (face unlock opens the camera for up to 2 s). */
    private static final long CAMERA_SMOOTH_DELAY_MS = 2500;
    /** The light goes back on below this share of the lux threshold (no flicker at the edge). */
    private static final float LUX_ON_RATIO = 0.7f;
    private static final long LUX_DEBOUNCE_MS = 2000;
    /**
     * After a wake-up the last session's result counts until the first reading, if it is not older
     * than this. Rooms seldom change in that time, and a wrong guess lasts only until that reading.
     * Older: the light waits for the reading.
     */
    private static final long LUX_RECENT_MS = 10 * 60 * 1000;
    /** No reading at all by then: do not keep the light off because of the last result. */
    private static final long LUX_FIRST_MAX_MS = 1000;
    /** Stock EpdManagerService: 0.1 of the full light while a call rings with the light off. */
    private static final float CALL_LIGHT_BRIGHTNESS = 0.1f;
    private static final String BACK_LCD_STATE = "/sys/lt7911c/lt7911c_back_lcd_states";
    private static final String KEY_CLEAR = "hisense_eink_clear";
    /** Our own panel must not count as the "app in front". */
    static final String PANEL_PACKAGE = "com.hisense.a10.einkpanel";
    private static final String BACK_SCREEN_ENABLE = "/sys/lt7911c/lt7911c_back_screen_enable";
    // E-ink touch controller (fts_ts); the colour screen has its own (jadard, /sys/ctp1).
    private static final String EINK_TOUCH_ENABLE = "/sys/ctp/ctp_func/tpenable";
    // E-ink TCON sleep (as stock EpdManagerService while the colour screen is active): the panel
    // goes blank and stops updating; the composer's frames for it fail harmlessly meanwhile.
    private static final String EINK_TCON_SLEEP = "/sys/bus/i2c/devices/8-0006/sleep";

    private static final int MODE_DEFAULT = 1; // Balanced (as EinkSettingsActivity)
    private static final int WARMTH_DEFAULT = 1;

    // Hisense's colour-temperature tables (stock EpdManagerService, build 105).
    // Index = warmth level - 1; warm + cold = 1 for every level.
    private static final float[] WARM_PERCENT = {
        0.0f, 0.022f, 0.0441f, 0.0663f, 0.0886f, 0.111f, 0.1335f, 0.156f, 0.1787f,
        0.2014f, 0.2242f, 0.2471f, 0.2701f, 0.2932f, 0.3164f, 0.3397f, 0.3631f, 0.3866f,
        0.4101f, 0.4338f, 0.4576f, 0.4814f, 0.5054f, 0.5294f, 0.5536f, 0.5778f, 0.6022f,
        0.6266f, 0.6512f, 0.6758f, 0.7006f, 0.7254f, 0.7504f, 0.7755f, 0.8006f, 0.8259f,
    };
    private static final float[] COLD_PERCENT = {
        1.0f, 0.978f, 0.9559f, 0.9337f, 0.9114f, 0.889f, 0.8665f, 0.844f, 0.8213f,
        0.7986f, 0.7758f, 0.7529f, 0.7299f, 0.7068f, 0.6836f, 0.6603f, 0.6369f, 0.6134f,
        0.5899f, 0.5662f, 0.5425f, 0.5186f, 0.4946f, 0.4706f, 0.4464f, 0.4222f, 0.3978f,
        0.3734f, 0.3489f, 0.3242f, 0.2994f, 0.2746f, 0.2496f, 0.2245f, 0.1994f, 0.1741f,
    };

    private final HandlerThread mThread = new HandlerThread(TAG);
    private Handler mHandler;
    private DisplayManager mDisplayManager;
    private LockScreen mLockScreen;
    private int mLastWarm = -1;
    private int mLastCold = -1;
    private int mLastMode = -1;
    private volatile String mForegroundPackage;
    private volatile boolean mLightOff;
    private volatile boolean mColourActive;
    private boolean mInCall; // service thread
    private boolean mEarlyLight; // service thread: awake, the display is still held off
    private float mLastBrightness; // service thread: last one shown (> 0)

    // Auto Smooth (service thread): cameras in use, a video playing.
    private final Set<String> mCamerasInUse = new HashSet<>();
    private boolean mCameraSmooth;
    private boolean mVideoPlaying;

    // Lux threshold (service thread).
    private SensorManager mSensorManager;
    private Sensor mLightSensor;
    private boolean mLuxListening;
    private boolean mTooBright;
    private boolean mLuxPending; // the pending debounce switches mTooBright
    private boolean mLuxFirst; // first reading since the screen came on: apply at once
    private boolean mLuxGuess; // there is a result: a reading, or a recent one from last time
    private boolean mLastTooBright; // when the sensor was last switched off
    private long mLastLuxTime = -LUX_RECENT_MS; // elapsedRealtime of that

    private static volatile EinkService sInstance;

    /** Used by KeyHandler, which runs in the same process (system_server). */
    static EinkService getInstance() {
        return sInstance;
    }

    /** Package of the last real app in front (for the panel). */
    String getForegroundPackage() {
        return mForegroundPackage;
    }

    public EinkService(Context context) {
        super(context);
    }

    @Override
    public void onStart() {
        mThread.start();
        mHandler = new SafeHandler(mThread.getLooper());
        sInstance = this;
    }

    @Override
    public void onBootPhase(int phase) {
        if (phase == PHASE_SYSTEM_SERVICES_READY) {
            mHandler.post(() -> {
                forceClientComposition();
                applyMode();
            });
        } else if (phase == PHASE_THIRD_PARTY_APPS_CAN_START) {
            mHandler.post(this::startFrontLight);
            mLockScreen = new LockScreen(getContext(), mHandler, () -> mColourActive);
            mHandler.post(mLockScreen::start);
            registerAwakeObserver();
            registerSettingsObservers();
            registerTaskListener();
        } else if (phase == PHASE_BOOT_COMPLETED) {
            mHandler.post(() -> {
                // Re-assert in case SurfaceFlinger was not ready earlier.
                forceClientComposition();
                applyFirstBootDefaults();
                applyUwbDefaultOff();
            });
        }
    }

    /**
     * The service thread. An exception that nobody catches here would end system_server, at worst
     * at every start (boot loop): log it and go on with the next message.
     */
    private static final class SafeHandler extends Handler {
        SafeHandler(Looper looper) {
            super(looper);
        }

        @Override
        public void dispatchMessage(Message msg) {
            try {
                super.dispatchMessage(msg);
            } catch (RuntimeException | LinkageError e) {
                Slog.e(TAG, "error on the e-ink service thread", e);
            }
        }
    }

    // ---- going to sleep, waking up ----------------------------------------------

    private void registerAwakeObserver() {
        ActivityTaskManagerInternal atm =
                LocalServices.getService(ActivityTaskManagerInternal.class);
        if (atm == null) {
            Slog.w(TAG, "no wake-up signal, lock image and light follow the display");
            return;
        }
        // Override every method, also the ones not needed: the interface has empty defaults in the
        // source, but the shrunk services.jar has none for onKeyguardStateChanged. Without it here
        // system_server crashes at every start (tools/check-image-linkage.py finds such gaps).
        atm.registerScreenObserver(new ActivityTaskManagerInternal.ScreenObserver() {
            @Override
            public void onAwakeStateChanged(boolean isAwake) {
                mHandler.post(() -> {
                    updateEarlyLight(isAwake);
                    mLockScreen.onAwakeChanged(isAwake);
                });
            }

            @Override
            public void onKeyguardStateChanged(boolean isShowing) {}

            @Override
            public void onKeyguardGoingAway() {
                mHandler.post(mLockScreen::onKeyguardGoingAway);
            }
        });
        // Not FaceManager.registerBiometricStateListener(): FaceProvider does not report
        // authentication there. This is the signal SystemUI uses (BiometricStatusRepository).
        BiometricManager biometrics = getContext().getSystemService(BiometricManager.class);
        if (biometrics == null) {
            Slog.w(TAG, "face state unavailable: no BiometricManager");
            return;
        }
        try {
            biometrics.registerAuthenticationStateListener(new AuthenticationStateListener.Stub() {
                @Override
                public void onAuthenticationStarted(AuthenticationStartedInfo info) {
                    if (info.getBiometricSourceType() == BiometricSourceType.FACE) {
                        mLockScreen.onFaceRunning(true);
                    }
                }

                @Override
                public void onAuthenticationStopped(AuthenticationStoppedInfo info) {
                    if (info.getBiometricSourceType() == BiometricSourceType.FACE) {
                        mLockScreen.onFaceRunning(false);
                    }
                }

                @Override public void onAuthenticationAcquired(AuthenticationAcquiredInfo info) {}
                @Override public void onAuthenticationError(AuthenticationErrorInfo info) {}
                @Override public void onAuthenticationFailed(AuthenticationFailedInfo info) {}
                @Override public void onAuthenticationHelp(AuthenticationHelpInfo info) {}
                @Override public void onAuthenticationSucceeded(AuthenticationSucceededInfo info) {}
            });
        } catch (RuntimeException | LinkageError e) {
            Slog.w(TAG, "face state unavailable: " + e.getMessage());
        }
    }

    // ---- SurfaceFlinger -------------------------------------------------------

    private void forceClientComposition() {
        IBinder flinger = ServiceManager.getService("SurfaceFlinger");
        if (flinger == null) {
            Slog.w(TAG, "SurfaceFlinger not available");
            return;
        }
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken("android.ui.ISurfaceComposer");
            data.writeInt(1);
            flinger.transact(1008, data, null, 0);
            Slog.i(TAG, "forced GPU (client) composition");
        } catch (RemoteException | SecurityException e) {
            Slog.e(TAG, "SurfaceFlinger 1008 failed", e);
        } finally {
            data.recycle();
        }
    }

    // ---- E-ink mode -------------------------------------------------------------

    private int defaultMode() {
        return Settings.System.getIntForUser(getContext().getContentResolver(),
                KEY_MODE, MODE_DEFAULT, UserHandle.USER_SYSTEM);
    }

    private Map<String, Integer> readAppModes() {
        Map<String, Integer> map = new HashMap<>();
        String raw = Settings.System.getStringForUser(getContext().getContentResolver(),
                KEY_APP_MODES, UserHandle.USER_SYSTEM);
        if (raw == null) return map;
        for (String entry : raw.split(",")) {
            int colon = entry.lastIndexOf(':');
            if (colon <= 0) continue;
            try {
                map.put(entry.substring(0, colon).trim(),
                        Integer.parseInt(entry.substring(colon + 1).trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return map;
    }

    private void writeAppModes(Map<String, Integer> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            if (sb.length() > 0) sb.append(',');
            sb.append(e.getKey()).append(':').append(e.getValue());
        }
        Settings.System.putStringForUser(getContext().getContentResolver(), KEY_APP_MODES,
                sb.toString(), UserHandle.USER_SYSTEM);
    }

    private int currentModeFor(String pkg) {
        if (pkg != null) {
            Integer m = readAppModes().get(pkg);
            if (m != null) return m;
        }
        return defaultMode();
    }

    private void applyMode() {
        int mode = currentModeFor(mForegroundPackage);
        if (mode != 1 && mode != 3 && mode != 6 && mode != 9) {
            Slog.w(TAG, "ignoring invalid mode " + mode);
            mode = MODE_DEFAULT;
        }
        // Stock: a camera preview or a video in Clear/Balanced ghosts badly, use Smooth.
        if ((mode == 1 || mode == 3) && (mCameraSmooth || mVideoPlaying)
                && Settings.System.getIntForUser(getContext().getContentResolver(),
                        KEY_AUTO_SMOOTH, 1, UserHandle.USER_SYSTEM) != 0) {
            mode = 6;
        }
        int value = mode;
        if ((mode == 1 || mode == 6) && isListed(KEY_APP_ENHANCE, mForegroundPackage)) {
            value |= ENHANCE_FLAG;
        }
        if (value == mLastMode) return;
        if (writeNode(EPD_DISPLAY_MODE, Integer.toString(value))) {
            mLastMode = value;
            Slog.i(TAG, "e-ink mode 0x" + Integer.toHexString(value));
        }
    }

    /** pkg is in the comma-separated package list stored under key. */
    private boolean isListed(String key, String pkg) {
        if (pkg == null) return false;
        String raw = Settings.System.getStringForUser(getContext().getContentResolver(),
                key, UserHandle.USER_SYSTEM);
        if (raw == null) return false;
        for (String p : raw.split(",")) {
            if (pkg.equals(p.trim())) return true;
        }
        return false;
    }

    /** Side button click: full refresh to clear ghosting. */
    void forceClear() {
        mHandler.post(() -> {
            if (writeNode(EPD_FORCE_CLEAR, "1")) Slog.i(TAG, "force clear");
        });
    }

    /** Side button double click: next mode for the app in front, remembered per app. */
    void cycleModeForForegroundApp() {
        mHandler.post(() -> {
            String pkg = mForegroundPackage;
            int current = currentModeFor(pkg);
            int next = MODE_CYCLE[0];
            for (int i = 0; i < MODE_CYCLE.length; i++) {
                if (MODE_CYCLE[i] == current) {
                    next = MODE_CYCLE[(i + 1) % MODE_CYCLE.length];
                    break;
                }
            }
            if (pkg != null) {
                Map<String, Integer> map = readAppModes();
                map.put(pkg, next);
                writeAppModes(map); // observer re-applies
            } else {
                Settings.System.putIntForUser(getContext().getContentResolver(), KEY_MODE,
                        next, UserHandle.USER_SYSTEM);
            }
            Slog.i(TAG, "mode for " + pkg + " -> " + next);
        });
    }

    /** Side button "Clear/Smooth": toggle the app in front between Clear (3) and Smooth (6). */
    void toggleClearSmoothForForegroundApp() {
        mHandler.post(() -> {
            String pkg = mForegroundPackage;
            int next = currentModeFor(pkg) == 3 ? 6 : 3;
            if (pkg != null) {
                Map<String, Integer> map = readAppModes();
                map.put(pkg, next);
                writeAppModes(map);
            } else {
                Settings.System.putIntForUser(getContext().getContentResolver(), KEY_MODE,
                        next, UserHandle.USER_SYSTEM);
            }
            Slog.i(TAG, "clear/smooth for " + pkg + " -> " + next);
        });
    }

    /** Front light off/on (brightness setting unchanged), persisted for the panel. */
    void toggleFrontLight() {
        mHandler.post(() -> toggleSetting(KEY_LIGHT_OFF));
    }

    /** Side button / panel: switch between e-ink and colour screen. */
    void toggleColourScreen() {
        mHandler.post(() -> toggleSetting(KEY_BACK_SCREEN));
    }

    // Flip the stored setting itself, not the state its observer applied: two quick presses
    // would otherwise both see the old state and write the same value.
    private void toggleSetting(String key) {
        ContentResolver cr = getContext().getContentResolver();
        int current = Settings.System.getIntForUser(cr, key, 0, UserHandle.USER_SYSTEM);
        Settings.System.putIntForUser(cr, key, current != 0 ? 0 : 1, UserHandle.USER_SYSTEM);
    }

    private void applyColourScreen() {
        boolean on = Settings.System.getIntForUser(getContext().getContentResolver(),
                KEY_BACK_SCREEN, 0, UserHandle.USER_SYSTEM) != 0;
        if (on && !"1".equals(readNode(BACK_LCD_STATE))) {
            Slog.i(TAG, "colour screen not attached, staying on e-ink");
            Settings.System.putIntForUser(getContext().getContentResolver(), KEY_BACK_SCREEN, 0,
                    UserHandle.USER_SYSTEM);
            return;
        }
        if (!writeNode(BACK_SCREEN_ENABLE, on ? "1" : "0") && on) {
            // Leave the setting at 0 so the next toggle tries again (an unchanged setting
            // would not notify the observer, and the toggle would be stuck).
            Slog.w(TAG, "colour screen bridge did not answer, staying on e-ink");
            Settings.System.putIntForUser(getContext().getContentResolver(), KEY_BACK_SCREEN, 0,
                    UserHandle.USER_SYSTEM);
            return;
        }
        // Switching off goes on even when the bridge did not answer (e.g. after a detach).
        boolean changed = mColourActive != on;
        mColourActive = on;
        mLastWarm = -1;
        mLastCold = -1;
        updateFrontLight();
        if (changed) setNavForColourScreen(on);
        // Colour screen active: e-ink off as stock - touch off (taps on the back of the
        // phone) and the TCON asleep (blank, no updates).
        // The TCON sleeps a moment later: when switching from the side-button panel, an
        // immediate sleep froze the panel mid-transition instead of blanking it.
        if (on) {
            writeNode(EINK_TOUCH_ENABLE, "0");
            mHandler.removeCallbacks(mClearAfterWake);
            mHandler.removeCallbacks(mTconSleep);
            mHandler.postDelayed(mTconSleep, TCON_SLEEP_DELAY_MS);
        }
        mHandler.removeCallbacks(mDetachPoll);
        if (on) mHandler.postDelayed(mDetachPoll, DETACH_POLL_MS);
        Slog.i(TAG, "colour screen " + (on ? "active" : "off"));
        copyColourStateToOtherUsers(on);
        // Back on the e-ink (also after a detach, when the bridge may not answer): TCON awake,
        // touch on.
        if (!on) {
            mHandler.removeCallbacks(mTconSleep);
            writeNode(EINK_TCON_SLEEP, "0");
            writeNode(EINK_TOUCH_ENABLE, "1");
            if (mLockScreen != null) mLockScreen.redrawSoon();
            // The e-ink only redraws when the content changes: after a detach nothing on
            // screen changes, so the panel stayed empty until the next update. Force a
            // full refresh once the TCON is awake again.
            mHandler.removeCallbacks(mClearAfterWake);
            mHandler.postDelayed(mClearAfterWake, CLEAR_AFTER_WAKE_MS);
        }
    }

    // Apps read hisense_back_screen for their own user (Aperture flips its preview while the
    // colour screen is active); the device-wide value lives in the owner's settings, so
    // give every other user a copy. Unchanged values are not rewritten (no observer loop).
    private void copyColourStateToOtherUsers(boolean on) {
        android.os.UserManager um = getContext().getSystemService(android.os.UserManager.class);
        if (um == null) return;
        ContentResolver cr = getContext().getContentResolver();
        int value = on ? 1 : 0;
        for (android.content.pm.UserInfo user : um.getAliveUsers()) {
            if (user.id == UserHandle.USER_SYSTEM) continue;
            if (Settings.System.getIntForUser(cr, KEY_BACK_SCREEN, 0, user.id) != value) {
                Settings.System.putIntForUser(cr, KEY_BACK_SCREEN, value, user.id);
            }
        }
    }

    private static final long TCON_SLEEP_DELAY_MS = 1000;
    private final Runnable mTconSleep = () -> {
        if (mColourActive) writeNode(EINK_TCON_SLEEP, "1");
    };

    private static final long CLEAR_AFTER_WAKE_MS = 300;
    private final Runnable mClearAfterWake = () -> {
        // Not while the screen is off: the lock image (bitmap mode) owns the panel then.
        android.os.PowerManager pm = getContext().getSystemService(android.os.PowerManager.class);
        if (pm != null && !pm.isInteractive()) return;
        if (!mColourActive && writeNode(EPD_FORCE_CLEAR, "1")) {
            Slog.i(TAG, "force clear (back on e-ink)");
        }
    };

    // While the colour screen is active, check every 2 s that it is still attached
    // (the detach uevent's DEVPATH differs from what stock observes).
    private static final long DETACH_POLL_MS = 2000;
    private final Runnable mDetachPoll = new Runnable() {
        @Override
        public void run() {
            if (!mColourActive) return;
            if (!"1".equals(readNode(BACK_LCD_STATE))) {
                Slog.i(TAG, "colour screen detached (poll), back to e-ink");
                Settings.System.putIntForUser(getContext().getContentResolver(),
                        KEY_BACK_SCREEN, 0, UserHandle.USER_SYSTEM);
                return;
            }
            mHandler.postDelayed(this, DETACH_POLL_MS);
        }
    };

    // Gestures are hard to use at the edges of the small colour screen: use the
    // 3-button bar while it is active and restore the user's mode afterwards.
    private static final String NAV_CATEGORY = "android.theme.customization.navbar";
    private static final String NAV_3BUTTON = "com.android.internal.systemui.navbar.threebutton";
    // Persisted so a reboot while the colour screen is active does not leave the
    // 3-button bar on for good.
    private static final String KEY_SAVED_NAV = "hisense_saved_nav_overlay";

    private void setNavForColourScreen(boolean colour) {
        try {
            android.content.om.IOverlayManager om = android.content.om.IOverlayManager.Stub
                    .asInterface(ServiceManager.getService(Context.OVERLAY_SERVICE));
            if (om == null) return;
            if (colour) {
                String current = null;
                for (String pkg : new String[] {
                        "com.android.internal.systemui.navbar.gestural", NAV_3BUTTON,
                        "com.android.internal.systemui.navbar.twobutton"}) {
                    android.content.om.OverlayInfo info = om.getOverlayInfo(pkg,
                            UserHandle.USER_SYSTEM);
                    if (info != null && info.isEnabled()) current = pkg;
                }
                if (current == null || NAV_3BUTTON.equals(current)) return;
                Settings.System.putStringForUser(getContext().getContentResolver(),
                        KEY_SAVED_NAV, current, UserHandle.USER_SYSTEM);
                om.setEnabledExclusiveInCategory(NAV_3BUTTON, UserHandle.USER_SYSTEM);
            } else {
                restoreSavedNav(om);
            }
        } catch (RemoteException | RuntimeException e) {
            Slog.w(TAG, "navigation mode switch failed: " + e.getMessage());
        }
    }

    private void restoreSavedNav(android.content.om.IOverlayManager om) throws RemoteException {
        String saved = Settings.System.getStringForUser(getContext().getContentResolver(),
                KEY_SAVED_NAV, UserHandle.USER_SYSTEM);
        if (saved == null || saved.isEmpty()) return;
        android.content.om.OverlayInfo threeButton = om.getOverlayInfo(NAV_3BUTTON,
                UserHandle.USER_SYSTEM);
        if (threeButton != null && threeButton.isEnabled()) {
            om.setEnabledExclusiveInCategory(saved, UserHandle.USER_SYSTEM);
            Slog.i(TAG, "navigation mode restored: " + saved);
        } else {
            // The user picked another navigation mode meanwhile: keep it.
            Slog.i(TAG, "navigation mode changed by the user, not restoring " + saved);
        }
        Settings.System.putStringForUser(getContext().getContentResolver(), KEY_SAVED_NAV, "",
                UserHandle.USER_SYSTEM);
    }

    private void startColourScreenObserver() {
        // A reboot while the colour screen was active: restore the user's navigation mode.
        try {
            android.content.om.IOverlayManager om = android.content.om.IOverlayManager.Stub
                    .asInterface(ServiceManager.getService(Context.OVERLAY_SERVICE));
            if (om != null) restoreSavedNav(om);
        } catch (RemoteException | RuntimeException e) {
            Slog.w(TAG, "navigation restore failed: " + e.getMessage());
        }
        // Attach/detach of the colour screen (stock observes the same DEVPATH).
        new UEventObserver() {
            @Override
            public void onUEvent(UEventObserver.UEvent event) {
                mHandler.post(() -> {
                    if (mColourActive && !"1".equals(readNode(BACK_LCD_STATE))) {
                        Slog.i(TAG, "colour screen detached, back to e-ink");
                        Settings.System.putIntForUser(getContext().getContentResolver(),
                                KEY_BACK_SCREEN, 0, UserHandle.USER_SYSTEM);
                    }
                });
            }
        }.startObserving("lt7911c");
        // Always start on the e-ink screen.
        Settings.System.putIntForUser(getContext().getContentResolver(), KEY_BACK_SCREEN, 0,
                UserHandle.USER_SYSTEM);
        applyColourScreen();
    }

    private void readLightOff() {
        mLightOff = Settings.System.getIntForUser(getContext().getContentResolver(),
                KEY_LIGHT_OFF, 0, UserHandle.USER_SYSTEM) != 0;
        mLastWarm = -1;
        mLastCold = -1;
    }

    private void registerTaskListener() {
        try {
            ActivityTaskManager.getService().registerTaskStackListener(new TaskStackListener() {
                @Override
                public void onTaskMovedToFront(ActivityManager.RunningTaskInfo info) {
                    onForegroundTask(info);
                }

                // A new task does not always report onTaskMovedToFront, but it may also be
                // created behind the app in front or on another display: check which task
                // actually has focus.
                @Override
                public void onTaskCreated(int taskId, android.content.ComponentName name) {
                    mHandler.post(EinkService.this::checkFocusedTask);
                }

                @Override
                public void onTaskFocusChanged(int taskId, boolean focused) {
                    if (focused) mHandler.post(EinkService.this::checkFocusedTask);
                }
            });
        } catch (RemoteException e) {
            Slog.e(TAG, "registerTaskStackListener failed", e);
        }
    }

    private void checkFocusedTask() {
        try {
            ActivityTaskManager.RootTaskInfo info =
                    ActivityTaskManager.getService().getFocusedRootTaskInfo();
            if (info == null || info.topActivity == null) return;
            if (info.displayId != Display.DEFAULT_DISPLAY) return;
            onForegroundPackage(info.topActivity.getPackageName());
        } catch (RemoteException | RuntimeException e) {
            Slog.w(TAG, "focused task unavailable: " + e.getMessage());
        }
    }

    private void onForegroundTask(ActivityManager.RunningTaskInfo info) {
        if (info == null || info.topActivity == null) return;
        if (info.displayId != Display.DEFAULT_DISPLAY) return;
        onForegroundPackage(info.topActivity.getPackageName());
    }

    private void onForegroundPackage(String pkg) {
        if (pkg == null || pkg.equals(mForegroundPackage) || PANEL_PACKAGE.equals(pkg)) return;
        mForegroundPackage = pkg;
        mHandler.post(() -> {
            applyMode();
            scheduleSwitchClear();
        });
    }

    // Stock "clear when the activity changes": one full refresh 0.5 s after the switch (once
    // the new app has drawn), then none for 6 s, so quick back-and-forth does not flash.
    private static final long SWITCH_CLEAR_DELAY_MS = 500;
    private static final long SWITCH_CLEAR_GAP_MS = 6000;
    private long mLastSwitchClear = -SWITCH_CLEAR_GAP_MS;

    private void scheduleSwitchClear() {
        if (Settings.System.getIntForUser(getContext().getContentResolver(), KEY_CLEAR_ON_SWITCH,
                0, UserHandle.USER_SYSTEM) == 0) {
            return;
        }
        if (android.os.SystemClock.elapsedRealtime() - mLastSwitchClear < SWITCH_CLEAR_GAP_MS) {
            return;
        }
        mHandler.removeCallbacks(mSwitchClear);
        mHandler.postDelayed(mSwitchClear, SWITCH_CLEAR_DELAY_MS);
    }

    private final Runnable mSwitchClear = () -> {
        // Not while the lock image (bitmap mode) or the colour screen owns the panel.
        android.os.PowerManager pm = getContext().getSystemService(android.os.PowerManager.class);
        if (mColourActive || (pm != null && !pm.isInteractive())) return;
        mLastSwitchClear = android.os.SystemClock.elapsedRealtime();
        if (writeNode(EPD_FORCE_CLEAR, "1")) Slog.i(TAG, "force clear (app switch)");
    };

    // ---- Front light ----------------------------------------------------------

    // ---- Auto Smooth: camera in use, video playing ----------------------------------

    private void startAutoSmooth() {
        CameraManager cameras = getContext().getSystemService(CameraManager.class);
        if (cameras != null) {
            try {
                cameras.registerAvailabilityCallback(new CameraManager.AvailabilityCallback() {
                    @Override
                    public void onCameraUnavailable(String cameraId) {
                        mCamerasInUse.add(cameraId);
                        mHandler.removeCallbacks(mCameraSmoothOn);
                        mHandler.postDelayed(mCameraSmoothOn, CAMERA_SMOOTH_DELAY_MS);
                    }

                    @Override
                    public void onCameraAvailable(String cameraId) {
                        mCamerasInUse.remove(cameraId);
                        if (mCamerasInUse.isEmpty()) {
                            mHandler.removeCallbacks(mCameraSmoothOn);
                            if (mCameraSmooth) {
                                mCameraSmooth = false;
                                applyMode();
                            }
                        }
                    }
                }, mHandler);
            } catch (RuntimeException e) {
                Slog.w(TAG, "camera callback unavailable: " + e.getMessage());
            }
        }
        AudioManager audio = getContext().getSystemService(AudioManager.class);
        if (audio != null) {
            audio.registerAudioPlaybackCallback(new AudioManager.AudioPlaybackCallback() {
                @Override
                public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                    boolean video = false;
                    for (AudioPlaybackConfiguration c : configs) {
                        if (c.getPlayerState() == AudioPlaybackConfiguration.PLAYER_STATE_STARTED
                                && c.getAudioAttributes().getContentType()
                                        == AudioAttributes.CONTENT_TYPE_MOVIE) {
                            video = true;
                            break;
                        }
                    }
                    if (video != mVideoPlaying) {
                        mVideoPlaying = video;
                        applyMode();
                    }
                }
            }, mHandler);
        }
    }

    private final Runnable mCameraSmoothOn = () -> {
        if (mCamerasInUse.isEmpty() || mCameraSmooth) return;
        mCameraSmooth = true;
        applyMode();
    };

    // ---- Warm light at night, lux threshold -----------------------------------------

    private int setting(String key, int def) {
        return Settings.System.getIntForUser(getContext().getContentResolver(), key, def,
                UserHandle.USER_SYSTEM);
    }

    private boolean nightLightNow() {
        if (setting(KEY_NIGHT_LIGHT, 0) == 0) return false;
        int start = setting(KEY_NIGHT_START, NIGHT_START_DEFAULT);
        int end = setting(KEY_NIGHT_END, NIGHT_END_DEFAULT);
        if (start == end) return false;
        Calendar now = Calendar.getInstance();
        int m = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        return start < end ? m >= start && m < end : m >= start || m < end;
    }

    // Re-check the warmth when the night starts or ends (a non-waking alarm: with the screen
    // off nothing is lit, and screen on re-applies the light anyway).
    private final AlarmManager.OnAlarmListener mNightEdge = this::onNightEdge;

    private void onNightEdge() {
        updateFrontLight();
        scheduleNightEdge();
    }

    private void scheduleNightEdge() {
        AlarmManager alarms = getContext().getSystemService(AlarmManager.class);
        if (alarms == null) return;
        alarms.cancel(mNightEdge);
        if (setting(KEY_NIGHT_LIGHT, 0) == 0) return;
        int start = setting(KEY_NIGHT_START, NIGHT_START_DEFAULT);
        int end = setting(KEY_NIGHT_END, NIGHT_END_DEFAULT);
        if (start == end) return;
        Calendar now = Calendar.getInstance();
        long next = Long.MAX_VALUE;
        for (int edge : new int[] {start, end}) {
            Calendar c = (Calendar) now.clone();
            c.set(Calendar.HOUR_OF_DAY, edge / 60);
            c.set(Calendar.MINUTE, edge % 60);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            if (!c.after(now)) c.add(Calendar.DAY_OF_MONTH, 1);
            next = Math.min(next, c.getTimeInMillis());
        }
        alarms.setExact(AlarmManager.RTC, next, TAG + ".night", mNightEdge, mHandler);
    }

    /**
     * Listens to the light sensor only while it matters: screen on and a threshold set. Works with
     * manual and adaptive brightness (adaptive raises the light in bright rooms, which an e-ink
     * screen does not need; Android only accepts rising curves, so this is the way round it).
     */
    private void updateLuxListener(boolean screenOn) {
        if (mSensorManager == null) {
            mSensorManager = getContext().getSystemService(SensorManager.class);
            if (mSensorManager != null) {
                mLightSensor = mSensorManager.getDefaultSensor(Sensor.TYPE_LIGHT);
            }
        }
        if (mLightSensor == null) return;
        boolean want = screenOn && setting(KEY_LUX_OFF, 0) > 0;
        if (want == mLuxListening) return;
        mLuxListening = want;
        long now = android.os.SystemClock.elapsedRealtime();
        if (want) {
            mLuxFirst = true;
            mLuxGuess = now - mLastLuxTime < LUX_RECENT_MS;
            mTooBright = mLuxGuess && mLastTooBright;
            mHandler.postDelayed(mLuxMissing, LUX_FIRST_MAX_MS);
            mSensorManager.registerListener(mLuxListener, mLightSensor,
                    SensorManager.SENSOR_DELAY_NORMAL, mHandler);
        } else {
            mSensorManager.unregisterListener(mLuxListener);
            mHandler.removeCallbacks(mLuxSwitch);
            mHandler.removeCallbacks(mLuxMissing);
            if (!mLuxFirst) {
                mLastTooBright = mLuxPending != mTooBright; // pending: the last reading differs
                mLastLuxTime = now;
            }
            mLuxPending = false;
            mTooBright = false;
        }
    }

    private final SensorEventListener mLuxListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            float lux = event.values[0];
            int threshold = setting(KEY_LUX_OFF, 0);
            boolean bright = mTooBright ? lux > threshold * LUX_ON_RATIO : lux > threshold;
            if (mLuxFirst) {
                mLuxFirst = false;
                mHandler.removeCallbacks(mLuxMissing);
                if (bright != mTooBright || !mLuxGuess) {
                    mTooBright = bright;
                    mLuxGuess = true;
                    updateFrontLight();
                }
                return;
            }
            if (bright == mTooBright) {
                if (mLuxPending) {
                    mHandler.removeCallbacks(mLuxSwitch);
                    mLuxPending = false;
                }
            } else if (!mLuxPending) {
                mLuxPending = true;
                mHandler.postDelayed(mLuxSwitch, LUX_DEBOUNCE_MS);
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    private final Runnable mLuxMissing = () -> {
        Slog.w(TAG, "no light sensor reading");
        mTooBright = false;
        mLuxGuess = true;
        updateFrontLight();
    };

    private final Runnable mLuxSwitch = () -> {
        mLuxPending = false;
        mTooBright = !mTooBright;
        Slog.d(TAG, "room " + (mTooBright ? "bright: front light off" : "darker: front light on"));
        updateFrontLight();
    };

    private void startFrontLight() {
        mDisplayManager = getContext().getSystemService(DisplayManager.class);
        if (mDisplayManager == null) {
            Slog.e(TAG, "no DisplayManager, front light not managed");
            return;
        }
        mDisplayManager.registerDisplayListener(new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override public void onDisplayChanged(int displayId) {
                if (displayId == Display.DEFAULT_DISPLAY) updateFrontLight();
            }
        }, mHandler, DisplayManager.EVENT_TYPE_DISPLAY_BRIGHTNESS
                | DisplayManager.EVENT_TYPE_DISPLAY_STATE);
        // Colour screen: SystemUI asks "mirror this display?" for every new external display.
        // Only the colour screen connects while we have just powered it (it shares the
        // DisplayPort with USB-C, so no monitor can be attached at the same time): enable it
        // ourselves before SystemUI's 200 ms debounce shows the dialog. Monitors still ask.
        mDisplayManager.registerDisplayListener(new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override public void onDisplayChanged(int displayId) {}
            @Override public void onDisplayConnected(int displayId) {
                if (!mColourActive || displayId == Display.DEFAULT_DISPLAY) return;
                Slog.i(TAG, "colour screen connected as display " + displayId + ", enabling");
                try {
                    mDisplayManager.enableConnectedDisplay(displayId);
                } catch (RuntimeException e) {
                    Slog.w(TAG, "could not enable display " + displayId, e);
                }
            }
        }, mHandler, 0, DisplayManager.PRIVATE_EVENT_TYPE_DISPLAY_CONNECTION_CHANGED);
        // Screen on/off: the front light follows interactivity, not only the display state.
        android.content.IntentFilter filter = new android.content.IntentFilter();
        filter.addAction(android.content.Intent.ACTION_SCREEN_ON);
        filter.addAction(android.content.Intent.ACTION_SCREEN_OFF);
        getContext().registerReceiver(new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context context, android.content.Intent intent) {
                // Locking switches back to the e-ink, as stock does: the colour screen turns
                // off and the e-ink shows the lock image.
                if (android.content.Intent.ACTION_SCREEN_OFF.equals(intent.getAction())
                        && mColourActive) {
                    Slog.i(TAG, "screen off: colour screen off, back to e-ink");
                    Settings.System.putIntForUser(getContext().getContentResolver(),
                            KEY_BACK_SCREEN, 0, UserHandle.USER_SYSTEM);
                }
                updateFrontLight();
                applyMode();
            }
        }, filter, null, mHandler);
        // Calls: light the panel a little while ringing or in a call when the light is off.
        getContext().registerReceiver(new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context context, android.content.Intent intent) {
                updateCallState();
                // Telecom may update its state just after telephony's broadcast: check again.
                mHandler.postDelayed(EinkService.this::updateCallState, 1000);
            }
        }, new android.content.IntentFilter(
                android.telephony.TelephonyManager.ACTION_PHONE_STATE_CHANGED), null, mHandler);
        updateCallState();
    }

    /**
     * During a biometric unlock the display is held off (the panel keeps the lock image) and the
     * light would only come with the unlocked screen. Light the image from the wake-up on, with
     * the brightness the display will have. Only between a wake-up and display on: in a call the
     * proximity sensor turns the display off without the device going to sleep. "Off in
     * bright rooms": the sensor starts at the wake-up; until its first reading the last result
     * counts if it is recent, else the light waits.
     */
    private void updateEarlyLight(boolean awake) {
        mHandler.removeCallbacks(mEarlyLightEnd);
        if (!awake) {
            mEarlyLightEnd.run();
            return;
        }
        if (mDisplayManager == null) return;
        Display display = mDisplayManager.getDisplay(Display.DEFAULT_DISPLAY);
        String why = null;
        if (setting(KEY_LIGHT_EARLY, 1) == 0) {
            why = "switched off";
        } else if (mLightOff) {
            why = "the light is off";
        } else if (mColourActive) {
            why = "colour screen";
        } else if (display == null || display.getState() != Display.STATE_OFF) {
            why = "display is on";
        } else if (mInCall || isInCall()) {
            why = "call";
        }
        if (why != null) {
            // A speed-up that does nothing must be visible in the log.
            Slog.d(TAG, "early light skipped: " + why);
            return;
        }
        mEarlyLight = true;
        mHandler.postDelayed(mEarlyLightEnd, EARLY_LIGHT_MAX_MS);
        updateFrontLight();
        if (mEarlyLight && mLuxListening && (mTooBright || !mLuxGuess)) {
            Slog.d(TAG, "early light waits for the light sensor: "
                    + (mLuxGuess ? "room was bright" : "no recent reading"));
        }
    }

    private final Runnable mEarlyLightEnd = () -> {
        if (!mEarlyLight) return;
        mEarlyLight = false;
        updateFrontLight();
    };

    private boolean isInCall() {
        android.telecom.TelecomManager telecom =
                getContext().getSystemService(android.telecom.TelecomManager.class);
        try {
            // Ringing, dialling, active or on hold, any SIM or app.
            return telecom != null && telecom.isInCall();
        } catch (SecurityException e) {
            Slog.w(TAG, "call state unavailable: " + e.getMessage());
            return false;
        }
    }

    private void updateCallState() {
        boolean inCall = isInCall();
        if (inCall != mInCall) {
            mInCall = inCall;
            Slog.i(TAG, "call " + (inCall ? "started" : "ended"));
        }
        updateFrontLight();
    }

    private void updateFrontLight() {
        if (mDisplayManager == null) return;
        Display display = mDisplayManager.getDisplay(Display.DEFAULT_DISPLAY);
        // Only light the panel while the device is interactive (not while going to sleep).
        android.os.PowerManager pm = getContext().getSystemService(android.os.PowerManager.class);
        boolean interactive = pm == null || pm.isInteractive();
        boolean displayOn = display != null && display.getState() == Display.STATE_ON
                && interactive;
        if (mEarlyLight && (displayOn || !interactive || mColourActive)) {
            mEarlyLight = false;
            mHandler.removeCallbacks(mEarlyLightEnd);
        }
        boolean on = displayOn || mEarlyLight;
        // The brightness setting, also while the display is off.
        float brightness = mDisplayManager.getBrightness(Display.DEFAULT_DISPLAY);
        if (displayOn && brightness > 0f) {
            mLastBrightness = brightness;
        } else if (mEarlyLight && !(brightness > 0f)) {
            brightness = mLastBrightness;
        }
        boolean callLight = mLightOff && mInCall && Settings.System.getIntForUser(
                getContext().getContentResolver(), KEY_CALL_LIGHT, 1, UserHandle.USER_SYSTEM) != 0;
        if (callLight) brightness = CALL_LIGHT_BRIGHTNESS;
        updateLuxListener(on);
        boolean luxOff = mLuxListening && !callLight
                && (mTooBright || (mEarlyLight && !mLuxGuess));
        if (!on || (mLightOff && !callLight) || luxOff || mColourActive
                || Float.isNaN(brightness) || brightness < 0f) {
            brightness = 0f;
        }
        if (brightness > 1f) brightness = 1f;

        int level = Settings.System.getIntForUser(getContext().getContentResolver(),
                KEY_WARMTH, WARMTH_DEFAULT, UserHandle.USER_SYSTEM);
        if (nightLightNow()) {
            level = Math.max(level, setting(KEY_NIGHT_WARMTH, NIGHT_WARMTH_DEFAULT));
        }
        int index = Math.max(0, Math.min(WARM_PERCENT.length - 1, level - 1));

        float total = brightness * LIGHT_MAX;
        int warm = Math.min(LIGHT_MAX, Math.round(total * WARM_PERCENT[index]));
        int cold = Math.min(LIGHT_MAX, Math.round(total * COLD_PERCENT[index]));
        if (warm == mLastWarm && cold == mLastCold) return;
        boolean ok = writeNode(LIGHT_WARM, Integer.toString(warm));
        ok &= writeNode(LIGHT_COLD, Integer.toString(cold));
        if (ok) {
            mLastWarm = warm;
            mLastCold = cold;
        }
        Slog.d(TAG, "front light on=" + on + (mEarlyLight ? " (early)" : "")
                + " brightness=" + brightness
                + " level=" + (index + 1) + " warm=" + warm + " cold=" + cold);
    }

    // ---- Settings ---------------------------------------------------------------

    private void registerSettingsObservers() {
        ContentResolver cr = getContext().getContentResolver();
        ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                if (Settings.System.getUriFor(KEY_MODE).equals(uri)
                        || Settings.System.getUriFor(KEY_APP_MODES).equals(uri)) {
                    applyMode();
                } else if (Settings.System.getUriFor(KEY_CLEAR).equals(uri)) {
                    if (writeNode(EPD_FORCE_CLEAR, "1")) Slog.i(TAG, "force clear (panel)");
                } else if (Settings.System.getUriFor(KEY_LIGHT_OFF).equals(uri)) {
                    readLightOff();
                    updateFrontLight();
                } else if (Settings.System.getUriFor(KEY_BACK_SCREEN).equals(uri)) {
                    applyColourScreen();
                } else if (Settings.System.getUriFor(KEY_APP_ENHANCE).equals(uri)
                        || Settings.System.getUriFor(KEY_AUTO_SMOOTH).equals(uri)) {
                    mLastMode = -1;
                    applyMode();
                } else if (Settings.System.getUriFor(KEY_NIGHT_LIGHT).equals(uri)
                        || Settings.System.getUriFor(KEY_NIGHT_START).equals(uri)
                        || Settings.System.getUriFor(KEY_NIGHT_END).equals(uri)) {
                    scheduleNightEdge();
                    updateFrontLight();
                } else {
                    updateFrontLight();
                }
            }
        };
        // The owner's settings only: EinkPanel and the side button write them for user 0, and
        // copies for other users (hisense_back_screen) must not apply the switch again.
        for (String key : new String[] {KEY_MODE, KEY_WARMTH, KEY_APP_MODES, KEY_BACK_SCREEN,
                KEY_CLEAR, KEY_LIGHT_OFF, KEY_APP_ENHANCE, KEY_CALL_LIGHT, KEY_AUTO_SMOOTH,
                KEY_NIGHT_LIGHT, KEY_NIGHT_WARMTH, KEY_NIGHT_START, KEY_NIGHT_END, KEY_LUX_OFF}) {
            cr.registerContentObserver(Settings.System.getUriFor(key), false, observer,
                    UserHandle.USER_SYSTEM);
        }
        // mLightOff / mLastWarm / mLastCold belong to the service thread.
        mHandler.post(() -> {
            readLightOff();
            startColourScreenObserver();
            startAutoSmooth();
            scheduleNightEdge();
        });
    }

    private void applyFirstBootDefaults() {
        ContentResolver cr = getContext().getContentResolver();
        if (Settings.Global.getInt(cr, KEY_INITIALIZED, 0) != 0) return;
        // Animations make e-ink ghost and flash; stock sets all scales to 0.
        Settings.Global.putFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE, 0f);
        Settings.Global.putFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f);
        Settings.Global.putFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
        // Light theme: dark backgrounds ghost badly on e-ink (LineageOS defaults to dark).
        UiModeManager uiMode = getContext().getSystemService(UiModeManager.class);
        if (uiMode != null) {
            try {
                uiMode.setNightMode(UiModeManager.MODE_NIGHT_NO);
            } catch (RuntimeException e) {
                Slog.e(TAG, "setNightMode failed", e);
            }
        }
        // Debug (DSU test) builds only: the LineageOS setup wizard ignores
        // ro.setupwizard.mode, so mark setup done and disable the wizard here.
        if ("DISABLED".equals(android.os.SystemProperties.get("ro.setupwizard.mode"))) {
            Settings.Global.putInt(cr, Settings.Global.DEVICE_PROVISIONED, 1);
            Settings.Secure.putIntForUser(cr, Settings.Secure.USER_SETUP_COMPLETE, 1,
                    UserHandle.USER_SYSTEM);
            try {
                getContext().getPackageManager().setApplicationEnabledSetting(
                        "org.lineageos.setupwizard",
                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                        0);
            } catch (RuntimeException e) {
                Slog.w(TAG, "cannot disable setup wizard: " + e.getMessage());
            }
            Slog.i(TAG, "debug build: setup wizard skipped");
        }
        Settings.Global.putInt(cr, KEY_INITIALIZED, 1);
        Slog.i(TAG, "first boot: animations off, light theme");
    }

    /**
     * Stores "UWB off" once, as if the user had switched it off. The stock vendor declares UWB,
     * and the UWB module's own default is on: its "disabled until first toggle" (stock overlay,
     * rro_overlays/UwbResCommon_HNR667N) is only checked at boot, so switching airplane mode
     * off enabled UWB, failed and posted an "error enabling UWB" bug-report notification.
     * With the stored state off, every path keeps UWB off until the user switches it on.
     */
    private void applyUwbDefaultOff() {
        ContentResolver cr = getContext().getContentResolver();
        if (Settings.Global.getInt(cr, KEY_UWB_DEFAULT_OFF, 0) != 0) return;
        if (!getContext().getPackageManager().hasSystemFeature("android.hardware.uwb")) return;
        Object uwb = getContext().getSystemService("uwb");
        if (uwb == null) {
            Slog.w(TAG, "UWB service not available, default not stored");
            return;
        }
        try {
            // UwbManager lives in the UWB module (no compile-time dependency here).
            uwb.getClass().getMethod("setUwbEnabled", boolean.class).invoke(uwb, false);
            Settings.Global.putInt(cr, KEY_UWB_DEFAULT_OFF, 1);
            Slog.i(TAG, "UWB stored as off (until the user switches it on)");
        } catch (ReflectiveOperationException | RuntimeException e) {
            Slog.w(TAG, "cannot store UWB off: " + e);
        }
    }

    // ---- sysfs ------------------------------------------------------------------

    private static String readNode(String path) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(path))) {
            String line = r.readLine();
            return line != null ? line.trim() : null;
        } catch (IOException e) {
            Slog.w(TAG, "read " + path + " failed: " + e.getMessage());
            return null;
        }
    }

    private static boolean writeNode(String path, String value) {
        try (FileOutputStream out = new FileOutputStream(path)) {
            out.write(value.getBytes(StandardCharsets.US_ASCII));
            return true;
        } catch (IOException e) {
            Slog.e(TAG, "write " + value + " to " + path + " failed: " + e.getMessage());
            return false;
        }
    }
}
