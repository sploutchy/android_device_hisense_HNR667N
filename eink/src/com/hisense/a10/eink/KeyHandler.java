/*
 * Hisense A10 (HNR667N) side button.
 *
 * The extra side button sends scan code 510 on gpio-keys; our gpio-keys.kl maps
 * it to KEYCODE_MACRO_1. LineageOS's PhoneWindowManager loads this class through
 * config_deviceKeyHandlerLibs/Classes and offers every key event to it first.
 *
 * Click, double click and long press each run a configurable action
 * (Settings.System, written by EinkPanel's "Side button" page):
 *
 *   hisense_key_click   default "refresh"
 *   hisense_key_double  default "light_toggle"
 *   hisense_key_long    default "panel"
 *   hisense_key_app     package launched by the "app" action
 *
 * Actions: none, refresh, panel, mode_cycle, clear_smooth, light_toggle, screen_switch,
 * airplane, wifi_hotspot, page_up, page_down, play_pause, previous, next, back, assistant, app.
 * With the screen off the key is passed on unchanged.
 */

package com.hisense.a10.eink;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.hardware.input.InputManager;
import android.hardware.input.InputManagerGlobal;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.Slog;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;

import com.android.internal.os.DeviceKeyHandler;

public final class KeyHandler implements DeviceKeyHandler {
    private static final String TAG = "HisenseEinkKey";

    private static final int KEY = KeyEvent.KEYCODE_MACRO_1;
    private static final long LONG_PRESS_MS = 600;
    private static final long DOUBLE_CLICK_MS = 350;

    static final String KEY_CLICK = "hisense_key_click";
    static final String KEY_DOUBLE = "hisense_key_double";
    static final String KEY_LONG = "hisense_key_long";
    static final String KEY_APP = "hisense_key_app";

    static final String DEFAULT_CLICK = "refresh";
    static final String DEFAULT_DOUBLE = "light_toggle";
    static final String DEFAULT_LONG = "panel";

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Context mContext;
    private final PowerManager mPowerManager;

    private boolean mLongPressFired;
    private boolean mClickPending;

    // What the "wifi_hotspot" action switched off, to switch it back on next time.
    private boolean mWifiWasOn;
    private boolean mHotspotWasOn;

    private final Runnable mLongPress = () -> {
        mLongPressFired = true;
        if (isInteractive()) run(action(KEY_LONG, DEFAULT_LONG));
    };

    private final Runnable mSingleClick = () -> {
        mClickPending = false;
        if (isInteractive()) run(action(KEY_CLICK, DEFAULT_CLICK));
    };

    public KeyHandler(Context context) {
        mContext = context;
        mPowerManager = context.getSystemService(PowerManager.class);
    }

    @Override
    public KeyEvent handleKeyEvent(KeyEvent event) {
        if (event.getKeyCode() != KEY) return event;
        if (!isInteractive()) {
            // Screen went off during a press: drop pending actions, they would run with the
            // screen off.
            mHandler.post(this::cancelPending);
            return event;
        }
        // The click state belongs to the main thread, where the timers run: handle the
        // press there too (this method runs on the input thread).
        final int action = event.getAction();
        final int repeatCount = event.getRepeatCount();
        mHandler.post(() -> onKey(action, repeatCount));
        return null; // consumed
    }

    private void onKey(int keyAction, int repeatCount) {
        if (!isInteractive()) {
            cancelPending();
            return;
        }
        if (keyAction == KeyEvent.ACTION_DOWN) {
            if (repeatCount == 0) {
                mLongPressFired = false;
                mHandler.postDelayed(mLongPress, LONG_PRESS_MS);
            }
        } else if (keyAction == KeyEvent.ACTION_UP) {
            mHandler.removeCallbacks(mLongPress);
            if (!mLongPressFired) {
                String doubleAction = action(KEY_DOUBLE, DEFAULT_DOUBLE);
                if ("none".equals(doubleAction)) {
                    // No double click configured: react to a click at once.
                    run(action(KEY_CLICK, DEFAULT_CLICK));
                } else if (mClickPending) {
                    mHandler.removeCallbacks(mSingleClick);
                    mClickPending = false;
                    run(doubleAction);
                } else {
                    mClickPending = true;
                    mHandler.postDelayed(mSingleClick, DOUBLE_CLICK_MS);
                }
            }
        }
    }

    private boolean isInteractive() {
        return mPowerManager == null || mPowerManager.isInteractive();
    }

    private void cancelPending() {
        mHandler.removeCallbacks(mLongPress);
        mHandler.removeCallbacks(mSingleClick);
        mClickPending = false;
    }

    // Device-wide (owner's) settings, like the rest of the e-ink settings (EinkService).
    private String action(String key, String def) {
        String v = Settings.System.getStringForUser(mContext.getContentResolver(), key,
                UserHandle.USER_SYSTEM);
        return v != null ? v : def;
    }

    private void run(String action) {
        Slog.d(TAG, "side button action " + action);
        EinkService service = EinkService.getInstance();
        switch (action) {
            case "refresh":
                if (service != null) service.forceClear();
                break;
            case "panel":
                openPanel(service);
                break;
            case "mode_cycle":
                if (service != null) service.cycleModeForForegroundApp();
                break;
            case "clear_smooth":
                if (service != null) service.toggleClearSmoothForForegroundApp();
                break;
            case "light_toggle":
                if (service != null) service.toggleFrontLight();
                break;
            case "screen_switch":
                if (service != null) service.toggleColourScreen();
                break;
            case "airplane":
                toggleAirplaneMode();
                break;
            case "wifi_hotspot":
                toggleWifiAndHotspot();
                break;
            case "page_up":
                injectKey(KeyEvent.KEYCODE_PAGE_UP);
                break;
            case "page_down":
                injectKey(KeyEvent.KEYCODE_PAGE_DOWN);
                break;
            case "back":
                injectKey(KeyEvent.KEYCODE_BACK);
                break;
            case "play_pause":
                mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
                break;
            case "previous":
                mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
                break;
            case "next":
                mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT);
                break;
            case "assistant":
                start(new Intent(Intent.ACTION_VOICE_COMMAND));
                break;
            case "app":
                String pkg = action(KEY_APP, null);
                Intent launch = pkg == null ? null
                        : mContext.getPackageManager().getLaunchIntentForPackage(pkg);
                if (launch != null) start(launch);
                break;
            case "none":
            default:
                break;
        }
    }

    // As the Quick Settings tile does: ConnectivityManager switches the radios and broadcasts.
    private void toggleAirplaneMode() {
        boolean on = Settings.Global.getInt(mContext.getContentResolver(),
                Settings.Global.AIRPLANE_MODE_ON, 0) != 0;
        ConnectivityManager cm = mContext.getSystemService(ConnectivityManager.class);
        if (cm == null) return;
        try {
            cm.setAirplaneMode(!on);
            Slog.i(TAG, "airplane mode " + (on ? "off" : "on"));
        } catch (RuntimeException e) {
            Slog.e(TAG, "cannot switch airplane mode", e);
        }
    }

    // If Wi-Fi or the hotspot is on, switch both off and remember which were on; otherwise
    // switch those back on (Wi-Fi alone if nothing is remembered).
    @SuppressWarnings("deprecation")
    private void toggleWifiAndHotspot() {
        WifiManager wm = mContext.getSystemService(WifiManager.class);
        ConnectivityManager cm = mContext.getSystemService(ConnectivityManager.class);
        if (wm == null || cm == null) return;
        try {
            boolean wifiOn = wm.isWifiEnabled();
            boolean hotspotOn = wm.isWifiApEnabled();
            if (wifiOn || hotspotOn) {
                mWifiWasOn = wifiOn;
                mHotspotWasOn = hotspotOn;
                if (hotspotOn) cm.stopTethering(ConnectivityManager.TETHERING_WIFI);
                if (wifiOn) wm.setWifiEnabled(false);
                Slog.i(TAG, "wifi/hotspot off (wifi " + wifiOn + ", hotspot " + hotspotOn + ")");
            } else {
                boolean wifi = mWifiWasOn || !mHotspotWasOn;
                if (wifi) wm.setWifiEnabled(true);
                if (mHotspotWasOn) {
                    cm.startTethering(ConnectivityManager.TETHERING_WIFI, false,
                            new ConnectivityManager.OnStartTetheringCallback() {
                                @Override
                                public void onTetheringFailed() {
                                    Slog.w(TAG, "hotspot did not start");
                                }
                            }, mHandler);
                }
                Slog.i(TAG, "wifi/hotspot on (wifi " + wifi + ", hotspot " + mHotspotWasOn + ")");
            }
        } catch (RuntimeException e) {
            Slog.e(TAG, "cannot switch wifi/hotspot", e);
        }
    }

    private void openPanel(EinkService service) {
        Intent intent = new Intent()
                .setClassName(EinkService.PANEL_PACKAGE,
                        EinkService.PANEL_PACKAGE + ".PanelActivity")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (service != null && service.getForegroundPackage() != null) {
            intent.putExtra("package", service.getForegroundPackage());
        }
        start(intent);
    }

    private void start(Intent intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        try {
            mContext.startActivityAsUser(intent, UserHandle.CURRENT);
        } catch (ActivityNotFoundException | SecurityException e) {
            Slog.e(TAG, "cannot start " + intent, e);
        }
    }

    private void injectKey(int keyCode) {
        long now = SystemClock.uptimeMillis();
        for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            KeyEvent ev = new KeyEvent(now, now, action, keyCode, 0, 0,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM,
                    InputDevice.SOURCE_KEYBOARD);
            InputManagerGlobal.getInstance().injectInputEvent(ev,
                    InputManager.INJECT_INPUT_EVENT_MODE_ASYNC);
        }
    }

    private void mediaKey(int keyCode) {
        AudioManager am = mContext.getSystemService(AudioManager.class);
        if (am == null) return;
        long now = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
    }
}
