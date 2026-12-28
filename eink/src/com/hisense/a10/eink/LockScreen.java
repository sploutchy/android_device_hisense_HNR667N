/*
 * Hisense A10 (HNR667N) e-ink lock screen, like stock's "Wallpaper lock screen".
 *
 * When the display goes off, stock's keyguard renders an 824x1648 image and its
 * EpdManagerService hands it to the vendor composer: the image is written to
 * /kdebuginfo/edpd/bitmap.raw (RGB565 little-endian, grey, rows from the top left,
 * no header) and "1" is written to epd_commit_bitmap. The composer, which is in
 * "bitmap mode" while the display is off, powers the panel up, draws the image with
 * a full refresh and powers it down again (~2 s). Verified on our build 2026-12-05.
 * We do the same from system_server: no doze/AOD, the display is really off and the
 * image stays on the e-ink panel without power.
 *
 * With a clock (or notification icons / status) the image is redrawn every minute
 * from an exact wake-up alarm (system alarms are exempt from Doze limits), but only
 * committed when its content changed. During the night pause a sleep image is shown
 * and nothing is redrawn until the pause ends.
 *
 * Settings (Settings.System, written by EinkPanel's "E-ink lock screen" page):
 *   hisense_lock_style        0 wallpaper + clock (default) | 1 big clock |
 *                             2 current screen (keep the last frame, nothing drawn)
 *   hisense_lock_clock        0 | 1   clock + date (style 0; default 1)
 *   hisense_lock_notif        0 | 1   notification app icons, no content (default 1)
 *   hisense_lock_status       0 | 1   battery and next alarm (default 1)
 *   hisense_lock_night        0 | 1   night pause (default 1)
 *   hisense_lock_night_start  minutes after midnight (default 1320 = 22:00)
 *   hisense_lock_night_end    minutes after midnight (default 360 = 06:00)
 *   hisense_lock_moon         0 | 1   moon + text during the night pause (default 1)
 *   hisense_poweroff_image    0 | 1   picture on the e-ink while switched off (default 1)
 *   hisense_lock_interval     1 | 5 | 10  minutes between clock updates (default 1)
 *   hisense_lock_clock_bg     0 white card (default) | 1 white fade | 2 none: behind the clock
 *                             on a picture
 *   hisense_lock_summary      0 | 1   "unlocked N times, screen on X today" (default 0; counted
 *                             since midnight or the last restart)
 *   hisense_lock_media        0 | 1   title and artist while something plays (default 1)
 *
 * Speed switches (adb only, default 1; each works without the others):
 *   hisense_lock_early        0 | 1   draw the image file when going to sleep begins, not only
 *                                     once the display is off
 *   hisense_lock_keep_open    0 | 1   keep the panel powered between the last app frame and the
 *                                     lock image (marker frames, see below)
 *   hisense_panel_early       0 | 1   power the panel up while face unlock still searches
 *
 * What the composer does (from its disassembly and logs, 2026-12-25):
 *  - A commit is accepted only once the display is off. Before that the composer waits 80 ms,
 *    looks again and then drops it. Nothing stays pending, so an early commit gains nothing:
 *    the file is prepared early and committed when the display is reported off.
 *  - At display off it powers the panel down at once if its update thread is idle. The lock
 *    image then needs ~1.2 s: 0.3 s until the panel may be powered up again, 0.05 s to do so,
 *    0.82 s before the first refresh mode may be written. While the thread is busy with a frame
 *    (164 ms in Balanced, 341 ms in Clear, ~75-100 ms in Smooth, not at all in Speed) a commit
 *    is seen first, the panel stays powered and the image follows within ~0.2 s.
 *  - The thread drops frames that are identical to the last one. So while going to sleep a 2 x 2
 *    pixel marker in the corner changes its grey a few times: each change is a real frame and
 *    keeps the thread busy. The lock image covers it.
 *  - After a bitmap the composer powers the panel down. A frame that arrives in those ~30 ms is
 *    forgotten. If the display comes on shortly after a commit, one marker frame makes
 *    SurfaceFlinger send the whole screen again (epd_force_clear would redraw an old frame).
 *  - Display on during a bitmap is safe: the frame is kept and drawn after the bitmap.
 *
 * Switched off (like stock's "Display after power off"): at ACTION_SHUTDOWN (not for a
 * restart) the display is turned off, so the composer is in bitmap mode, and a "switched off"
 * image (the lock picture if one is set) is committed. Shutdown waits for the broadcast
 * (goAsync) until the composer has drawn it. The e-ink keeps it without power.
 *
 * Notification icons follow Android's lock screen settings for the user in front: none when
 * "notifications on the lock screen" is off (per user / work profile), none of a paused work
 * profile, and none that are secret (notification or channel lock screen visibility). While Do
 * Not Disturb hides notifications from the lock screen, only channels that may bypass it count.
 *
 * Now playing follows LineageOS' always-on display (SystemUI's KeyguardSliceProvider and
 * NotificationMediaManager): the first media notification whose session is playing; title, below
 * it the app's icon and the artist; "No title" if the title is empty; gone 2 s after a pause, so
 * buffering between two tracks does not flicker. Not shown when Android's "media on lock screen"
 * is off or the notification may not show on the lock screen (being silent does not matter: media
 * notifications usually are). Sessions are only watched while the display is off.
 *
 * Picture: Android's lock screen wallpaper of the user in front, when one is set separately
 * from the home wallpaper (EinkPanel sets it from the user's choice; the system wallpaper
 * picker works too). system_server may read its own wallpaper file, unlike files in user storage
 * (SELinux denies system_server on fuse). Converted to grey with dithering on change.
 */

package com.hisense.a10.eink;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.WallpaperManager;
import android.app.admin.DevicePolicyManager;
import android.app.INotificationManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.PowerManagerInternal;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.Slog;
import android.view.Display;
import android.view.SurfaceControl;

import com.android.server.LocalServices;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

final class LockScreen {
    private static final String TAG = "HisenseEinkLock";

    static final int WIDTH = 824;
    static final int HEIGHT = 1648;
    private static final String BITMAP_FILE = "/kdebuginfo/edpd/bitmap.raw";
    private static final String COMMIT_NODE =
            "/sys/devices/platform/soc/soc:qcom,dsi-display-primary/epd_commit_bitmap";
    static final String KEY_STYLE = "hisense_lock_style";
    static final String KEY_CLOCK = "hisense_lock_clock";
    static final String KEY_NOTIF = "hisense_lock_notif";
    static final String KEY_STATUS = "hisense_lock_status";
    static final String KEY_NIGHT = "hisense_lock_night";
    static final String KEY_NIGHT_START = "hisense_lock_night_start";
    static final String KEY_NIGHT_END = "hisense_lock_night_end";
    static final String KEY_MOON = "hisense_lock_moon";
    static final String KEY_POWEROFF = "hisense_poweroff_image";
    static final String KEY_INTERVAL = "hisense_lock_interval";
    static final String KEY_CLOCK_BG = "hisense_lock_clock_bg";
    static final String KEY_SUMMARY = "hisense_lock_summary";
    static final String KEY_MEDIA = "hisense_lock_media";
    private static final String[] KEYS = {
        KEY_STYLE, KEY_CLOCK, KEY_NOTIF, KEY_STATUS, KEY_NIGHT, KEY_NIGHT_START,
        KEY_NIGHT_END, KEY_MOON, KEY_INTERVAL, KEY_CLOCK_BG, KEY_SUMMARY,
        KEY_MEDIA,
    };
    // Read when needed, not in KEYS: they do not change what the image shows.
    private static final String KEY_EARLY = "hisense_lock_early";
    private static final String KEY_KEEP_OPEN = "hisense_lock_keep_open";
    private static final String KEY_PANEL_EARLY = "hisense_panel_early";
    private static final int CLOCK_BG_CARD = 0;
    private static final int CLOCK_BG_FADE = 1;
    /** Composer ~2 s per image; then let the shutdown go on. */
    private static final long SHUTDOWN_DRAW_MS = 3000;
    /** Never hold the shutdown longer than this (ShutdownThread itself gives up after 10 s). */
    private static final long SHUTDOWN_MAX_MS = 8000;

    private static final int STYLE_WALLPAPER = 0;
    private static final int STYLE_BIG_CLOCK = 1;
    private static final int STYLE_CURRENT = 2;

    /** The composer needs ~2 s per image; keep the CPU up until it is done. */
    private static final long WAKE_LOCK_MS = 3000;
    private static final int MAX_ICONS = 6;
    /** Notification icons: a centred row at the top, where a status bar would be. */
    private static final int ICON_SIZE = 40;
    private static final int ICON_GAP = 20;
    private static final int ICON_TOP = 56;
    private static final int ICON_PAD = 14; // white card around the row; ends above the clock's
    private static final int SUMMARY_HEIGHT = 106; // day summary line with its card and gap
    private static final String NOT_CHARGING = "plugged in, not charging";
    private static final String NOT_CHARGING_SHORT = "not charging"; // next to an alarm
    private static final int BELL_SPACE = 42; // the alarm's bell and the gap to its time

    /** Players send title, artist and state in pieces; LineageOS waits as long after a pause. */
    private static final long MEDIA_DELAY_MS = 2000;

    /** Marker frames while going to sleep: the display is off 50 to 110 ms after the start. */
    private static final int MARKER_STEPS = 4;
    private static final long MARKER_STEP_MS = 50;
    /** One marker frame this long after display on, when a commit was made shortly before. */
    private static final long RESEND_DELAY_MS = 300;
    /** From a commit until the panel is certainly drawn and powered down again. */
    private static final long PANEL_BUSY_MS = 2500;
    /** Early panel start: leave a finger on the power button this long to match first. */
    private static final long PANEL_EARLY_DELAY_MS = 200;

    private final Context mContext;
    private final Handler mHandler;
    private final BooleanSupplier mColourActive;
    private final ContentResolver mResolver;
    private DisplayManager mDisplayManager;
    private PowerManager mPowerManager;
    private AlarmManager mAlarmManager;
    private PowerManager.WakeLock mWakeLock;

    private boolean mScreenOff;
    private String mLastKey;
    private Bitmap mPicture;
    private int mPictureId = Integer.MIN_VALUE;
    private int mPictureUser = UserHandle.USER_NULL;
    private boolean mTickScheduled;
    private boolean mShuttingDown;
    private BroadcastReceiver.PendingResult mShutdownResult;

    // Now playing: the sessions watched while the display is off.
    private MediaSessionManager mSessionManager;
    private PowerManager.WakeLock mMediaWakeLock;
    private final List<MediaController> mControllers = new ArrayList<>();
    private boolean mWatchingMedia;
    private String mMediaSeen;

    // Speed-ups, see the top of the file.
    private String mReady; // State.exact() of the file when it is drawn but not committed yet
    private boolean mFileOnPanel; // the file is the lock image that was committed last
    private long mLastCommit = -PANEL_BUSY_MS; // elapsedRealtime
    private boolean mStale; // awake since the last lock image: the panel may show something else
    private int mDisplayState = Display.STATE_UNKNOWN;
    private boolean mKeyguardLeaving; // unlocked since the last sleep
    private volatile boolean mFaceRunning; // written on a binder thread
    private SurfaceControl mMarker;
    private int mMarkerSteps; // steps left

    // Output buffers, kept while the screen is off (a tick every minute), freed when it is on.
    private int[] mPixels;
    private ByteBuffer mRaw;

    // Day summary (since midnight or the last restart).
    private int mSummaryDay = -1;
    private int mUnlocks;
    private long mScreenOnMs;
    private long mScreenOnSince = -1; // elapsedRealtime of the last screen on, -1 while off

    private final AlarmManager.OnAlarmListener mTick = () -> {
        mTickScheduled = false;
        update(false);
    };

    LockScreen(Context context, Handler handler, BooleanSupplier colourActive) {
        mContext = context;
        mHandler = handler;
        mColourActive = colourActive;
        mResolver = context.getContentResolver();
    }

    /** Called on the service thread once settings and system services are up. */
    void start() {
        mDisplayManager = mContext.getSystemService(DisplayManager.class);
        mPowerManager = mContext.getSystemService(PowerManager.class);
        mAlarmManager = mContext.getSystemService(AlarmManager.class);
        mWakeLock = mPowerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG);
        mWakeLock.setReferenceCounted(false);
        mMediaWakeLock = mPowerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG + ":media");
        mMediaWakeLock.setReferenceCounted(false);

        mDisplayManager.registerDisplayListener(new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) {}
            @Override public void onDisplayRemoved(int displayId) {}
            @Override public void onDisplayChanged(int displayId) {
                if (displayId == Display.DEFAULT_DISPLAY) onDisplayState();
            }
        }, mHandler, DisplayManager.EVENT_TYPE_DISPLAY_STATE);

        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        mContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                onDisplayState();
            }
        }, filter, null, mHandler);

        mContext.registerReceiverForAllUsers(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                rollSummaryDay();
                mUnlocks++;
            }
        }, new IntentFilter(Intent.ACTION_USER_PRESENT), null, mHandler);
        if (mPowerManager.isInteractive()) mScreenOnSince = android.os.SystemClock.elapsedRealtime();

        mContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                onShutdown(this);
            }
        }, new IntentFilter(Intent.ACTION_SHUTDOWN), null, mHandler);

        // Clock set back or time zone changed: the scheduled tick would wait for the old
        // time, so redraw now (update() schedules the next tick from the new time).
        IntentFilter timeFilter = new IntentFilter(Intent.ACTION_TIME_CHANGED);
        timeFilter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        mContext.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (!mScreenOff) return;
                mLastKey = null;
                update(false);
            }
        }, timeFilter, null, mHandler);

        ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange, Uri uri) {
                mLastKey = null; // redraw with the new settings on the next screen off
            }
        };
        // The settings are the owner's (device-wide): other users' writes do not matter.
        for (String key : KEYS) {
            mResolver.registerContentObserver(Settings.System.getUriFor(key), false, observer,
                    UserHandle.USER_SYSTEM);
        }
    }

    // ---- screen state -----------------------------------------------------------

    private int displayState() {
        Display display = mDisplayManager.getDisplay(Display.DEFAULT_DISPLAY);
        return display == null ? Display.STATE_UNKNOWN : display.getState();
    }

    private void onDisplayState() {
        int state = displayState();
        if (state != mDisplayState) {
            mDisplayState = state;
            if (state == Display.STATE_OFF) {
                stopMarker();
            } else if (state == Display.STATE_ON
                    && SystemClock.elapsedRealtime() - mLastCommit < PANEL_BUSY_MS) {
                mHandler.removeCallbacks(mResend);
                mHandler.postDelayed(mResend, RESEND_DELAY_MS);
            }
        }
        boolean off = state == Display.STATE_OFF && !mPowerManager.isInteractive();
        if (!off) mStale = true;
        if (off == mScreenOff) return;
        mScreenOff = off;
        rollSummaryDay();
        long now = android.os.SystemClock.elapsedRealtime();
        if (off) {
            if (mScreenOnSince >= 0) mScreenOnMs += now - mScreenOnSince;
            mScreenOnSince = -1;
            mLastKey = null; // the panel showed something else meanwhile: always commit
            update(true);
            watchMedia();
        } else {
            unwatchMedia();
            mScreenOnSince = now;
            cancelTick();
            mHandler.removeCallbacks(mRedraw);
            freeBuffers();
        }
    }

    private void freeBuffers() {
        mPixels = null;
        mRaw = null;
    }

    /**
     * The device starts going to sleep or waking up: the earliest signal in system_server, sent
     * as soon as the power manager has changed the state. Going to sleep it comes 50 to 110 ms
     * before the display is off; waking up long before the display is on, which is held off
     * during a biometric unlock.
     */
    void onAwakeChanged(boolean awake) {
        mHandler.removeCallbacks(mPanelEarly);
        stopMarker();
        mReady = null;
        if (awake) {
            mStale = true;
            if (!mScreenOff) freeBuffers(); // drawn early, but the display never went off
            schedulePanelEarly();
            return;
        }
        mKeyguardLeaving = false;
        if (mShuttingDown || mPowerManager.isInteractive()) return; // awake again already
        if (displayState() == Display.STATE_OFF) {
            // Asleep again before the display came on: no display event follows. Draw again,
            // unless this signal is late and the image is there already.
            if (!mStale) return;
            mLastKey = null;
            if (mScreenOff) {
                update(true);
            } else {
                onDisplayState();
            }
            return;
        }
        int style = getInt(KEY_STYLE, STYLE_WALLPAPER);
        // Colour screen: the e-ink controller sleeps, redrawSoon() draws the image later.
        if (style == STYLE_CURRENT || mColourActive.getAsBoolean()) {
            skipped("early lock image and marker",
                    style == STYLE_CURRENT ? "style: current screen" : "colour screen");
            return;
        }
        if (getInt(KEY_KEEP_OPEN, 1) != 0) {
            startMarker(MARKER_STEPS);
        } else {
            skipped("marker", "switched off");
        }
        if (getInt(KEY_EARLY, 1) != 0) {
            prepare(style);
        } else {
            skipped("early lock image", "switched off");
        }
    }

    /** A speed-up that does nothing must be visible in the log. */
    private static void skipped(String what, String why) {
        Slog.d(TAG, what + " skipped: " + why);
    }

    /** Draws the image into the file; update() commits it, and again if it has changed by then. */
    private void prepare(int style) {
        try {
            if (style == STYLE_WALLPAPER) refreshPicture();
            State s = readState(style);
            if (drawFile(s)) mReady = s.exact();
        } catch (RuntimeException e) {
            Slog.e(TAG, "early lock image failed", e);
        }
    }

    private boolean drawFile(State s) {
        Bitmap image = render(s);
        try {
            return writeImage(image);
        } finally {
            image.recycle();
        }
    }

    // ---- marker frames ------------------------------------------------------------

    private final Runnable mMarkerStep = this::markerStep;

    private final Runnable mResend = () -> {
        if (mPowerManager.isInteractive() && getInt(KEY_KEEP_OPEN, 1) != 0) startMarker(1);
    };

    private void startMarker(int steps) {
        stopMarker();
        mMarkerSteps = steps;
        markerStep();
    }

    private void markerStep() {
        if (mMarkerSteps <= 0 || displayState() != Display.STATE_ON) {
            stopMarker();
            return;
        }
        try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
            if (mMarker == null) {
                mMarker = new SurfaceControl.Builder().setName(TAG + "Marker").setColorLayer()
                        .setCallsite(TAG).build();
                t.setLayerStack(mMarker, Display.DEFAULT_DISPLAY)
                        .setLayer(mMarker, Integer.MAX_VALUE)
                        .setSkipScreenshot(mMarker, true)
                        .setWindowCrop(mMarker, 2, 2)
                        .show(mMarker);
            }
            float grey = mMarkerSteps % 2 == 0 ? 0.5f : 0.3f;
            t.setColor(mMarker, new float[] {grey, grey, grey}).apply();
        } catch (RuntimeException e) {
            Slog.w(TAG, "marker frame failed: " + e.getMessage());
            mMarkerSteps = 0;
        }
        mMarkerSteps--;
        mHandler.postDelayed(mMarkerStep, MARKER_STEP_MS);
    }

    private void stopMarker() {
        mHandler.removeCallbacks(mMarkerStep);
        mHandler.removeCallbacks(mResend);
        mMarkerSteps = 0;
        if (mMarker == null) return;
        try (SurfaceControl.Transaction t = new SurfaceControl.Transaction()) {
            t.remove(mMarker).apply();
        } catch (RuntimeException e) {
            Slog.w(TAG, "marker not removed: " + e.getMessage());
        }
        mMarker = null;
    }

    // ---- early panel start ----------------------------------------------------------

    private final Runnable mPanelEarly = this::panelEarly;

    /** Face unlock searches (its state for the lock screen); called on a binder thread. */
    void onFaceRunning(boolean running) {
        mFaceRunning = running;
    }

    void onKeyguardGoingAway() {
        mKeyguardLeaving = true;
        mHandler.removeCallbacks(mPanelEarly);
    }

    private void schedulePanelEarly() {
        if (getInt(KEY_PANEL_EARLY, 1) == 0) {
            skipped("early panel start", "switched off");
            return;
        }
        PowerManagerInternal power = LocalServices.getService(PowerManagerInternal.class);
        PowerManager.WakeData wake = power == null ? null : power.getLastWakeup();
        // A fingerprint wake-up is recognised already: the display comes on at once.
        if (wake == null || wake.wakeReason != PowerManager.WAKE_REASON_POWER_BUTTON) {
            skipped("early panel start", wake == null ? "no wake-up data" : "woken by "
                    + PowerManager.wakeReasonToString(wake.wakeReason));
            return;
        }
        long at = Math.max(SystemClock.uptimeMillis(), wake.wakeTime + PANEL_EARLY_DELAY_MS);
        mHandler.postAtTime(mPanelEarly, at);
    }

    /**
     * Power button, and face unlock still searches: SystemUI holds the display off meanwhile.
     * Committing the image that is on the panel already makes the composer power the panel up
     * and get through the 0.82 s before it may draw. The unlocked screen follows ~0.4 s after
     * the image; without this it needs ~1.1 s after the display is on.
     */
    private void panelEarly() {
        long now = SystemClock.elapsedRealtime();
        String why = null;
        if (!mPowerManager.isInteractive()) {
            why = "asleep again";
        } else if (displayState() != Display.STATE_OFF) {
            why = "display is on";
        } else if (!mFaceRunning) {
            why = "face unlock is not searching";
        } else if (mKeyguardLeaving) {
            why = "unlocked already";
        } else if (mShuttingDown) {
            why = "switching off";
        } else if (!mFileOnPanel) {
            why = "the file is not the image on the panel";
        } else if (mColourActive.getAsBoolean()
                || getInt(KEY_STYLE, STYLE_WALLPAPER) == STYLE_CURRENT) {
            why = "colour screen or style: current screen";
        } else if (now - mLastCommit < PANEL_BUSY_MS) {
            why = "last lock image only " + (now - mLastCommit) + " ms ago"; // panel still busy
        }
        if (why != null) {
            skipped("early panel start", why);
            return;
        }
        if (commit()) {
            mLastCommit = now;
            Slog.d(TAG, "early panel start");
        }
    }

    // ---- now playing --------------------------------------------------------------

    private final MediaSessionManager.OnActiveSessionsChangedListener mSessionsListener =
            this::setControllers;

    private final MediaController.Callback mMediaCallback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            onMediaEvent();
        }

        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            onMediaEvent();
        }
    };

    private final Runnable mMediaRedraw = () -> update(false);

    private void watchMedia() {
        if (mWatchingMedia || mShuttingDown || getInt(KEY_MEDIA, 1) == 0
                || getInt(KEY_STYLE, STYLE_WALLPAPER) == STYLE_CURRENT) {
            return;
        }
        try {
            if (mSessionManager == null) {
                mSessionManager = mContext.getSystemService(MediaSessionManager.class);
            }
            if (mSessionManager == null) return;
            // All users: readMedia() only shows what the user in front may see.
            mSessionManager.addOnActiveSessionsChangedListener(null, UserHandle.ALL,
                    mHandler::post, mSessionsListener);
            mWatchingMedia = true;
            mMediaSeen = null;
            setControllers(mSessionManager.getActiveSessionsForUser(null, UserHandle.ALL));
        } catch (RuntimeException e) {
            Slog.w(TAG, "media sessions unavailable: " + e.getMessage());
        }
    }

    private void unwatchMedia() {
        mHandler.removeCallbacks(mMediaRedraw);
        if (!mWatchingMedia) return;
        mWatchingMedia = false;
        mSessionManager.removeOnActiveSessionsChangedListener(mSessionsListener);
        for (MediaController c : mControllers) c.unregisterCallback(mMediaCallback);
        mControllers.clear();
    }

    private void setControllers(List<MediaController> controllers) {
        if (!mWatchingMedia) return; // posted just before the display went on
        for (MediaController c : mControllers) c.unregisterCallback(mMediaCallback);
        mControllers.clear();
        if (controllers != null) mControllers.addAll(controllers);
        for (MediaController c : mControllers) c.registerCallback(mMediaCallback, mHandler);
        onMediaEvent();
    }

    /** Many players report their position all the time: only act when the text would change. */
    private void onMediaEvent() {
        if (!mWatchingMedia) return;
        StringBuilder playing = new StringBuilder();
        for (MediaController c : mControllers) {
            if (!isPlaying(c)) continue;
            MediaMetadata m = c.getMetadata();
            playing.append(c.getPackageName()).append('|')
                    .append(mediaText(m, MediaMetadata.METADATA_KEY_TITLE)).append('|')
                    .append(mediaText(m, MediaMetadata.METADATA_KEY_ARTIST)).append('|');
        }
        String seen = playing.toString();
        // Nothing playing when the display went off: the image just drawn is right.
        if (seen.equals(mMediaSeen == null ? "" : mMediaSeen)) return;
        mMediaSeen = seen;
        // After a pause nothing else keeps the CPU up until the redraw.
        mMediaWakeLock.acquire(MEDIA_DELAY_MS + 500);
        mHandler.removeCallbacks(mMediaRedraw);
        mHandler.postDelayed(mMediaRedraw, MEDIA_DELAY_MS);
    }

    /** As SystemUI's NotificationMediaManager.isPlayingState(). */
    private static boolean isPlaying(MediaController controller) {
        PlaybackState state = controller.getPlaybackState();
        if (state == null) return false;
        switch (state.getState()) {
            case PlaybackState.STATE_NONE:
            case PlaybackState.STATE_STOPPED:
            case PlaybackState.STATE_PAUSED:
            case PlaybackState.STATE_ERROR:
            case PlaybackState.STATE_CONNECTING:
            case PlaybackState.STATE_BUFFERING:
                return false;
            default:
                return true;
        }
    }

    private static String mediaText(MediaMetadata metadata, String key) {
        CharSequence text = metadata == null ? null : metadata.getText(key);
        return text == null ? "" : text.toString().replaceAll("\\s+", " ").trim();
    }

    private void readMedia(State s, int user) {
        try {
            if (Settings.Secure.getIntForUser(mResolver,
                    Settings.Secure.MEDIA_CONTROLS_LOCK_SCREEN, 1, user) == 0) {
                return;
            }
            Set<Integer> users = lockScreenNotificationUsers(user);
            if (users.isEmpty()) return;
            INotificationManager nm = NotificationManager.getService();
            StatusBarNotification[] active =
                    nm.getActiveNotificationsWithAttribution("android", null);
            if (active == null) return;
            for (StatusBarNotification sbn : active) {
                Notification n = sbn.getNotification();
                if (!n.isMediaNotification()) continue;
                int owner = sbn.getUserId() == UserHandle.USER_ALL ? user : sbn.getUserId();
                if (!users.contains(owner)) continue;
                MediaSession.Token token = n.extras.getParcelable(
                        Notification.EXTRA_MEDIA_SESSION, MediaSession.Token.class);
                if (token == null) continue;
                MediaController controller = new MediaController(mContext, token);
                if (!isPlaying(controller)) continue;
                if (n.visibility == Notification.VISIBILITY_SECRET || secretChannel(nm, sbn)) {
                    continue;
                }
                MediaMetadata metadata = controller.getMetadata();
                if (metadata == null) continue;
                String title = mediaText(metadata, MediaMetadata.METADATA_KEY_TITLE);
                s.mediaTitle = title.isEmpty() ? "No title" : title;
                s.mediaArtist = mediaText(metadata, MediaMetadata.METADATA_KEY_ARTIST);
                s.media = sbn;
                return;
            }
        } catch (Exception e) {
            Slog.w(TAG, "media unavailable: " + e.getMessage());
        }
    }

    /** The user set the channel to "Don't show" on the lock screen. Unknown counts as hidden. */
    private static boolean secretChannel(INotificationManager nm, StatusBarNotification sbn) {
        String channelId = sbn.getNotification().getChannelId();
        if (channelId == null) return false;
        try {
            NotificationChannel channel = nm.getNotificationChannelForPackage(
                    sbn.getPackageName(), sbn.getUid(), channelId, null, false);
            return channel != null
                    && channel.getLockscreenVisibility() == Notification.VISIBILITY_SECRET;
        } catch (Exception e) {
            return true;
        }
    }

    // ---- switched off -------------------------------------------------------------

    private void onShutdown(BroadcastReceiver receiver) {
        if (getInt(KEY_POWEROFF, 1) == 0) return;
        // ShutdownThread sets this before the broadcast: "1..." = restart, "0..." = power off.
        if (android.os.SystemProperties.get("sys.shutdown.requested", "").startsWith("1")) return;
        Slog.i(TAG, "shutdown: drawing the switched-off image");
        mShuttingDown = true;
        mShutdownResult = receiver.goAsync();
        mHandler.postDelayed(mFinishShutdown, SHUTDOWN_MAX_MS);
        mLastKey = null;
        if (mScreenOff) {
            update(true);
        } else {
            // Display off = composer in bitmap mode; onDisplayState() then draws the image.
            mPowerManager.goToSleep(android.os.SystemClock.uptimeMillis(),
                    PowerManager.GO_TO_SLEEP_REASON_POWER_BUTTON, 0);
        }
    }

    private final Runnable mFinishShutdown = () -> {
        if (mShutdownResult != null) {
            mShutdownResult.finish();
            mShutdownResult = null;
        }
    };

    /**
     * The e-ink TCON was just woken (colour screen switched off, e.g. by locking): commit the
     * lock image again once the panel is ready, in case it was drawn while the TCON slept.
     */
    void redrawSoon() {
        mHandler.removeCallbacks(mRedraw);
        mHandler.postDelayed(mRedraw, 1000);
    }

    private final Runnable mRedraw = () -> {
        if (!mScreenOff) return;
        mLastKey = null;
        update(true);
    };

    private void cancelTick() {
        if (mTickScheduled) {
            mAlarmManager.cancel(mTick);
            mTickScheduled = false;
        }
    }

    private void scheduleTick(long atMillis) {
        cancelTick();
        mAlarmManager.setExact(AlarmManager.RTC_WAKEUP, atMillis, TAG, mTick, mHandler);
        mTickScheduled = true;
    }

    private void onCommitted() {
        mReady = null;
        mFileOnPanel = true;
        mStale = false;
        mLastCommit = SystemClock.elapsedRealtime();
    }

    private void update(boolean screenJustOff) {
        if (!mScreenOff) return;
        if (mShuttingDown) {
            drawSwitchedOff();
            return;
        }
        int style = getInt(KEY_STYLE, STYLE_WALLPAPER);
        if (style == STYLE_CURRENT) return; // keep the last frame (stock "Current interface")
        // Reading the state needs no wake lock (the alarm holds one while this runs); only the
        // composer, which draws after commit(), needs the CPU up for a while.
        try {
            // Drawn a moment ago: commit first. Reading the state again takes ~10 ms, in which the
            // composer may power the panel down (seen 2026-12-26: closed 1 ms before the commit).
            String committed = null;
            if (screenJustOff && mReady != null && !mPowerManager.isInteractive()) {
                mWakeLock.acquire(WAKE_LOCK_MS);
                String ready = mReady;
                if (commit()) {
                    committed = ready;
                    onCommitted();
                    Slog.d(TAG, "lock image committed (drawn early)");
                } else {
                    mWakeLock.release();
                }
            }
            if (style == STYLE_WALLPAPER) refreshPicture();
            State s = readState(style);
            if (committed != null) {
                // Changed since it was drawn (rare): the right image follows below.
                boolean right = s.exact().equals(committed);
                mLastKey = right ? s.key : null;
                if (!right) Slog.d(TAG, "lock image changed meanwhile, drawn again");
            }
            if (!s.key.equals(mLastKey)) {
                mWakeLock.acquire(WAKE_LOCK_MS);
                boolean drawn = drawFile(s);
                if (mPowerManager.isInteractive()) {
                    // Woken meanwhile: no lock image under the finger. The next sleep draws it,
                    // also when the display does not come on before (onAwakeChanged).
                    mWakeLock.release();
                    mLastKey = null;
                    return;
                }
                if (drawn && commit()) {
                    mLastKey = s.key;
                    onCommitted();
                    Slog.d(TAG, "lock image committed");
                } else {
                    mWakeLock.release();
                }
            }
            if (s.nextUpdate > 0) scheduleTick(s.nextUpdate);
        } catch (RuntimeException e) {
            Slog.e(TAG, "lock image failed", e);
        }
    }

    private void drawSwitchedOff() {
        cancelTick();
        if ("off".equals(mLastKey)) return;
        mWakeLock.acquire(SHUTDOWN_MAX_MS);
        try {
            refreshPicture();
            Bitmap image = renderSwitchedOff();
            try {
                if (writeImage(image) && commit()) {
                    mLastKey = "off";
                    Slog.i(TAG, "switched-off image committed");
                }
            } finally {
                image.recycle();
            }
        } catch (RuntimeException e) {
            Slog.e(TAG, "switched-off image failed", e);
        }
        mHandler.removeCallbacks(mFinishShutdown);
        mHandler.postDelayed(mFinishShutdown, SHUTDOWN_DRAW_MS);
    }

    private Bitmap renderSwitchedOff() {
        Bitmap bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        p.setTextAlign(Paint.Align.CENTER);
        Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
        if (mPicture != null) {
            c.drawBitmap(mPicture, 0, 0, null);
            Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
            card.setColor(Color.WHITE);
            c.drawRect(0, 1420, WIDTH, HEIGHT, card);
            p.setTypeface(light);
            p.setTextSize(64);
            c.drawText("Switched off", WIDTH / 2f, 1520, p);
            p.setTypeface(regular);
            p.setTextSize(36);
            c.drawText("Hold the power button to switch on", WIDTH / 2f, 1590, p);
            return bmp;
        }
        // Power symbol: an open ring with a bar.
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setColor(Color.BLACK);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(18);
        ring.setStrokeCap(Paint.Cap.ROUND);
        float cx = WIDTH / 2f, cy = 640, r = 120;
        c.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), -60, 300, false, ring);
        c.drawLine(cx, cy - r - 30, cx, cy - 10, ring);
        p.setTypeface(light);
        p.setTextSize(72);
        c.drawText("Switched off", WIDTH / 2f, 940, p);
        p.setTypeface(regular);
        p.setTextSize(40);
        c.drawText("Hold the power button to switch on", WIDTH / 2f, 1010, p);
        return bmp;
    }

    // ---- what to show -------------------------------------------------------------

    private static final class State {
        int style;
        boolean night;
        boolean moon;
        boolean clock;
        String time;
        String ampm; // 12-hour format only
        String date;
        String nightEnd;
        List<StatusBarNotification> notifications = new ArrayList<>();
        int notificationCount;
        boolean status;
        int battery = -1;
        String charge = ""; // "charging" etc. while plugged in
        String alarm;
        String summary;
        StatusBarNotification media; // null: nothing playing (or not to be shown)
        String mediaTitle;
        String mediaArtist; // may be empty
        int clockBg;
        String key;
        long nextUpdate;

        /**
         * Everything the image shows: the key only has the packages of the notifications, but
         * their icons differ (and one of them may just have become hidden).
         */
        String exact() {
            StringBuilder sb = new StringBuilder(key);
            for (StatusBarNotification sbn : notifications) {
                sb.append('|').append(sbn.getKey()).append('@').append(sbn.getPostTime());
            }
            if (media != null) sb.append('|').append(media.getKey());
            return sb.toString();
        }
    }

    private State readState(int style) {
        State s = new State();
        s.style = style;
        Calendar now = Calendar.getInstance();
        int minuteOfDay = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
        int user = ActivityManager.getCurrentUser();
        boolean is24 = DateFormat.is24HourFormat(mContext, user);
        String timePattern = is24 ? "HH:mm" : "h:mm";

        int start = getInt(KEY_NIGHT_START, 22 * 60);
        int end = getInt(KEY_NIGHT_END, 6 * 60);
        s.night = getInt(KEY_NIGHT, 1) != 0 && inWindow(minuteOfDay, start, end);
        StringBuilder key = new StringBuilder().append(style);
        if (s.night) {
            s.moon = getInt(KEY_MOON, 1) != 0;
            Calendar endCal = (Calendar) now.clone();
            endCal.set(Calendar.HOUR_OF_DAY, end / 60);
            endCal.set(Calendar.MINUTE, end % 60);
            endCal.set(Calendar.SECOND, 0);
            endCal.set(Calendar.MILLISECOND, 0);
            if (!endCal.after(now)) endCal.add(Calendar.DAY_OF_MONTH, 1);
            s.nightEnd = DateFormat.format(timePattern, endCal).toString();
            s.nextUpdate = endCal.getTimeInMillis();
            s.key = key.append("|night|").append(s.moon).append('|').append(s.nightEnd)
                    .toString();
            return s;
        }

        s.clock = style == STYLE_BIG_CLOCK || getInt(KEY_CLOCK, 1) != 0;
        if (s.clock) {
            s.time = DateFormat.format(timePattern, now).toString();
            if (!is24) s.ampm = DateFormat.format("a", now).toString();
            String datePattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM");
            s.date = DateFormat.format(datePattern, now).toString();
            key.append('|').append(s.time).append('|').append(s.date);
        }
        if (getInt(KEY_MEDIA, 1) != 0) {
            readMedia(s, user);
            if (s.media != null) {
                key.append("|media|").append(s.media.getPackageName()).append('|')
                        .append(s.mediaTitle).append('|').append(s.mediaArtist);
            }
        }
        boolean notif = getInt(KEY_NOTIF, 1) != 0;
        if (notif) {
            readNotifications(s, user);
            for (StatusBarNotification sbn : s.notifications) {
                key.append('|').append(sbn.getPackageName());
            }
            key.append('|').append(s.notificationCount);
        }
        if (getInt(KEY_SUMMARY, 0) != 0) {
            rollSummaryDay();
            s.summary = summaryText();
            key.append('|').append(s.summary);
        }
        s.clockBg = getInt(KEY_CLOCK_BG, CLOCK_BG_CARD);
        key.append('|').append(s.clockBg);
        s.status = getInt(KEY_STATUS, 1) != 0;
        if (s.status) {
            Intent battery = mContext.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) s.battery = level * 100 / scale;
                s.charge = chargeText(battery);
            }
            AlarmManager.AlarmClockInfo next = mAlarmManager.getNextAlarmClock(user);
            if (next != null) {
                s.alarm = DateFormat.format(is24 ? "EEE HH:mm" : "EEE h:mm a",
                        next.getTriggerTime()).toString();
            }
            key.append('|').append(s.battery).append('|').append(s.charge)
                    .append('|').append(s.alarm);
        }
        // Wallpaper ids count per user.
        s.key = key.append('|').append(style == STYLE_WALLPAPER ? mPictureUser + ":" + mPictureId
                : "").toString();

        if (s.clock || notif || s.status) {
            // Next full minute, or the next multiple of the interval (also picks up
            // notifications and battery changes).
            int interval = getInt(KEY_INTERVAL, 1);
            if (interval != 5 && interval != 10) interval = 1;
            Calendar next = (Calendar) now.clone();
            next.set(Calendar.SECOND, 0);
            next.set(Calendar.MILLISECOND, 0);
            next.add(Calendar.MINUTE, interval - now.get(Calendar.MINUTE) % interval);
            s.nextUpdate = next.getTimeInMillis();
            // Never sleep past the start of the night pause.
            if (getInt(KEY_NIGHT, 1) != 0 && start != end) {
                Calendar startCal = (Calendar) now.clone();
                startCal.set(Calendar.HOUR_OF_DAY, start / 60);
                startCal.set(Calendar.MINUTE, start % 60);
                startCal.set(Calendar.SECOND, 0);
                startCal.set(Calendar.MILLISECOND, 0);
                if (!startCal.after(now)) startCal.add(Calendar.DAY_OF_MONTH, 1);
                s.nextUpdate = Math.min(s.nextUpdate, startCal.getTimeInMillis());
            }
        } else if (getInt(KEY_NIGHT, 1) != 0 && start != end) {
            // Nothing to update but the night pause: switch to the sleep image when it starts.
            Calendar startCal = (Calendar) now.clone();
            startCal.set(Calendar.HOUR_OF_DAY, start / 60);
            startCal.set(Calendar.MINUTE, start % 60);
            startCal.set(Calendar.SECOND, 0);
            startCal.set(Calendar.MILLISECOND, 0);
            if (!startCal.after(now)) startCal.add(Calendar.DAY_OF_MONTH, 1);
            s.nextUpdate = startCal.getTimeInMillis();
        }
        return s;
    }

    /**
     * After the battery level. By the battery status, not only the plug: with Charging control's
     * limit reached the charger is plugged in, but the status is "discharging".
     */
    private static String chargeText(Intent battery) {
        if (battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0) return "";
        switch (battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
            case BatteryManager.BATTERY_STATUS_FULL:
                return "full";
            case BatteryManager.BATTERY_STATUS_DISCHARGING:
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING:
                return NOT_CHARGING;
            default:
                return "charging";
        }
    }

    private static boolean inWindow(int minute, int start, int end) {
        if (start == end) return false;
        return start < end ? minute >= start && minute < end : minute >= start || minute < end;
    }

    private void readNotifications(State s, int user) {
        s.notificationCount = 0;
        try {
            Set<Integer> users = lockScreenNotificationUsers(user);
            if (users.isEmpty()) return;
            INotificationManager nm = NotificationManager.getService();
            StatusBarNotification[] active =
                    nm.getActiveNotificationsWithAttribution("android", null);
            if (active == null) return;
            // Android's lock screen: "Hide silent conversations and notifications" (unset =
            // hidden, as SystemUI reads it) for the user in front.
            boolean hideSilent = Settings.Secure.getIntForUser(mResolver,
                    Settings.Secure.LOCK_SCREEN_SHOW_SILENT_NOTIFICATIONS, 0, user) == 0;
            boolean dndHides = dndHidesFromLockScreen(nm);
            Set<String> seen = new LinkedHashSet<>();
            for (StatusBarNotification sbn : active) {
                if (sbn.isOngoing() || !sbn.isClearable()) continue;
                Notification n = sbn.getNotification();
                if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                int owner = sbn.getUserId() == UserHandle.USER_ALL ? user : sbn.getUserId();
                if (!users.contains(owner)) continue;
                if (n.visibility == Notification.VISIBILITY_SECRET) continue;
                if (hiddenByChannel(nm, sbn, hideSilent, dndHides)) continue;
                s.notificationCount++;
                if (seen.add(sbn.getPackageName()) && s.notifications.size() < MAX_ICONS) {
                    s.notifications.add(sbn);
                }
            }
        } catch (Exception e) {
            Slog.w(TAG, "notifications unavailable: " + e.getMessage());
        }
    }

    /**
     * The user in front and its profiles whose notifications may show on the lock screen, as
     * Android's lock screen decides: none if the user turned them off, no paused work profile,
     * no profile that turned them off.
     */
    private Set<Integer> lockScreenNotificationUsers(int user) {
        Set<Integer> users = new HashSet<>();
        if (!showsOnLockScreen(user)) return users;
        users.add(user);
        UserManager um = mContext.getSystemService(UserManager.class);
        if (um == null) return users;
        for (int profile : um.getEnabledProfileIds(user)) {
            if (profile == user) continue;
            if (um.isQuietModeEnabled(UserHandle.of(profile))) continue;
            if (showsOnLockScreen(profile)) users.add(profile);
        }
        return users;
    }

    private boolean showsOnLockScreen(int user) {
        if (Settings.Secure.getIntForUser(mResolver,
                Settings.Secure.LOCK_SCREEN_SHOW_NOTIFICATIONS, 1, user) == 0) {
            return false;
        }
        // A device or work-profile admin may forbid notifications on the lock screen
        // (as SystemUI's NotificationLockscreenUserManager checks).
        DevicePolicyManager dpm = mContext.getSystemService(DevicePolicyManager.class);
        return dpm == null || (dpm.getKeyguardDisabledFeatures(null, user)
                & DevicePolicyManager.KEYGUARD_DISABLE_SECURE_NOTIFICATIONS) == 0;
    }

    /** Do Not Disturb is on and hides notifications from the lock screen / shade list. */
    private boolean dndHidesFromLockScreen(INotificationManager nm) {
        if (Settings.Global.getInt(mResolver, Settings.Global.ZEN_MODE,
                Settings.Global.ZEN_MODE_OFF) == Settings.Global.ZEN_MODE_OFF) {
            return false;
        }
        try {
            NotificationManager.Policy policy = nm.getConsolidatedNotificationPolicy();
            return policy != null && (policy.suppressedVisualEffects
                    & NotificationManager.Policy.SUPPRESSED_EFFECT_NOTIFICATION_LIST) != 0;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * The channel is hidden from the lock screen: "Don't show" / secret, minimised, silent
     * (importance below default, like SystemUI's "not high priority") when silent ones are hidden,
     * or held back by Do Not Disturb (approximation: SystemUI uses the per-notification ranking,
     * here only channels that may bypass Do Not Disturb still show).
     */
    private static boolean hiddenByChannel(INotificationManager nm, StatusBarNotification sbn,
            boolean hideSilent, boolean dndHides) {
        String channelId = sbn.getNotification().getChannelId();
        if (channelId == null) return dndHides;
        try {
            NotificationChannel channel = nm.getNotificationChannelForPackage(
                    sbn.getPackageName(), sbn.getUid(), channelId, null, false);
            if (channel == null) return dndHides;
            if (dndHides && !channel.canBypassDnd()) return true;
            return channel.getLockscreenVisibility() == Notification.VISIBILITY_SECRET
                    || channel.getImportance() <= NotificationManager.IMPORTANCE_MIN
                    || (hideSilent
                            && channel.getImportance() < NotificationManager.IMPORTANCE_DEFAULT);
        } catch (Exception e) {
            return dndHides;
        }
    }

    // ---- day summary --------------------------------------------------------------

    private void rollSummaryDay() {
        int day = Calendar.getInstance().get(Calendar.DAY_OF_YEAR);
        if (day == mSummaryDay) return;
        mSummaryDay = day;
        mUnlocks = 0;
        mScreenOnMs = 0;
        if (mScreenOnSince >= 0) mScreenOnSince = android.os.SystemClock.elapsedRealtime();
    }

    private String summaryText() {
        // The image is drawn before the display is off: count the time since it came on.
        long onMs = mScreenOnMs
                + (mScreenOnSince >= 0 ? SystemClock.elapsedRealtime() - mScreenOnSince : 0);
        long minutes = onMs / 60000;
        String on = minutes >= 60 ? (minutes / 60) + " h " + (minutes % 60) + " min"
                : minutes + " min";
        return "Unlocked " + mUnlocks + (mUnlocks == 1 ? " time" : " times") + " · screen on "
                + on + " today";
    }

    // ---- drawing ------------------------------------------------------------------

    private Bitmap render(State s) {
        Bitmap bmp = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);
        Typeface regular = Typeface.create("sans-serif", Typeface.NORMAL);
        boolean picture = mPicture != null && s.style == STYLE_WALLPAPER && !s.night;
        if (picture) c.drawBitmap(mPicture, 0, 0, null);

        if (s.night) {
            if (s.moon) drawNight(c, p, s, light, regular);
            drawHint(c, p, regular, picture);
            return bmp;
        }

        if (picture && s.clockBg == CLOCK_BG_FADE) {
            // White at the top, fading into the picture below the last line of the top block
            // (icons, clock, day summary, now playing), so all of it stays readable.
            int fadeEnd = topBlockBottom(s);
            if (fadeEnd > 0) {
                float height = (fadeEnd + 20) / 0.75f;
                Paint fade = new Paint();
                fade.setShader(new LinearGradient(0, 0, 0, height, new int[] {
                        Color.WHITE, Color.WHITE, Color.TRANSPARENT}, new float[] {0f, 0.75f, 1f},
                        Shader.TileMode.CLAMP));
                c.drawRect(0, 0, WIDTH, height, fade);
            }
        }
        // Own white cards behind the icons and the summary only with "White card".
        boolean cards = picture && s.clockBg == CLOCK_BG_CARD;

        int y; // bottom of the clock block
        if (s.style == STYLE_BIG_CLOCK) {
            p.setTypeface(light);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(280);
            if (s.ampm == null) {
                c.drawText(s.time, WIDTH / 2f, 760, p);
            } else {
                // Time and AM/PM centred as one block; smaller digits when it would not fit.
                Paint small = new Paint(p);
                small.setTextSize(56);
                small.setTextAlign(Paint.Align.LEFT);
                float ampmWidth = 20 + small.measureText(s.ampm);
                float max = WIDTH - 2 * 32 - ampmWidth;
                float timeWidth = p.measureText(s.time);
                if (timeWidth > max) {
                    p.setTextSize(280 * max / timeWidth);
                    timeWidth = p.measureText(s.time);
                }
                float left = (WIDTH - timeWidth - ampmWidth) / 2f;
                c.drawText(s.time, left + timeWidth / 2f, 760, p);
                c.drawText(s.ampm, left + timeWidth + 20, 760, small);
            }
            p.setTypeface(regular);
            p.setTextSize(52);
            c.drawText(s.date, WIDTH / 2f, 860, p);
            y = 860;
        } else if (s.clock) {
            p.setTypeface(light);
            p.setTextAlign(Paint.Align.LEFT);
            p.setTextSize(200);
            float timeWidth = p.measureText(s.time);
            if (s.ampm != null) {
                p.setTextSize(56);
                timeWidth += 16 + p.measureText(s.ampm);
            }
            p.setTextSize(44);
            float dateWidth = p.measureText(s.date);
            if (picture && s.clockBg == CLOCK_BG_CARD) {
                // White card behind the clock so it stays readable on any picture.
                Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
                card.setColor(Color.WHITE);
                c.drawRoundRect(new RectF(32, 120, 56 + Math.max(timeWidth, dateWidth) + 40,
                        400), 24, 24, card);
            }
            p.setTextSize(200);
            c.drawText(s.time, 56, 320, p);
            if (s.ampm != null) {
                float right = 56 + p.measureText(s.time);
                p.setTextSize(56);
                c.drawText(s.ampm, right + 16, 320, p);
            }
            p.setTypeface(regular);
            p.setTextSize(44);
            c.drawText(s.date, 60, 380, p);
            y = 420;
        } else {
            y = 160;
        }

        if (!s.notifications.isEmpty()) drawNotifications(c, p, s, cards, regular);
        if (s.summary != null) {
            drawSummary(c, p, s, y + 70, cards, regular);
            y += s.style == STYLE_BIG_CLOCK ? 70 : SUMMARY_HEIGHT;
        }
        if (s.media != null) {
            if (s.style == STYLE_BIG_CLOCK) {
                // In the middle of the free space down to the battery line (or the hint).
                // The text itself starts 28 below drawMedia's top and ends 8 above its height.
                float below = s.status ? 1467 : 1568;
                y = Math.round((y + 12 + below - (28 + mediaHeight(s) - 8)) / 2f);
            }
            drawMedia(c, p, s, y, cards, regular);
        }
        if (s.status) drawStatus(c, p, s, regular, picture);
        drawHint(c, p, regular, picture);
        return bmp;
    }

    /**
     * Bottom of the top block of the picture style (the same layout as drawn above): notification
     * icon row, date, day summary line, now playing. 0 when the block is empty.
     */
    private static int topBlockBottom(State s) {
        int bottom = s.clock ? 400
                : s.notifications.isEmpty() ? 0 : ICON_TOP + ICON_SIZE + ICON_PAD;
        int y = s.clock ? 420 : 160;
        if (s.summary != null) {
            bottom = y + 70 + 16;
            y += SUMMARY_HEIGHT;
        }
        if (s.media != null) bottom = y + mediaHeight(s);
        return bottom;
    }

    private static int mediaHeight(State s) {
        return s.mediaArtist.isEmpty() ? 76 : 130;
    }

    /** Title, below it the app's icon and the artist, as on LineageOS' always-on display. */
    private void drawMedia(Canvas c, Paint p, State s, int top, boolean withCard,
            Typeface regular) {
        boolean centre = s.style == STYLE_BIG_CLOCK;
        int max = WIDTH - 120, icon = 40, gap = 14;
        TextPaint titlePaint = new TextPaint(p);
        titlePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titlePaint.setTextSize(44);
        titlePaint.setTextAlign(Paint.Align.LEFT);
        TextPaint artistPaint = new TextPaint(titlePaint);
        artistPaint.setTypeface(regular);
        artistPaint.setTextSize(36);
        String title = TextUtils.ellipsize(s.mediaTitle, titlePaint, max,
                TextUtils.TruncateAt.END).toString();
        String artist = TextUtils.ellipsize(s.mediaArtist, artistPaint, max - icon - gap,
                TextUtils.TruncateAt.END).toString();
        float titleWidth = titlePaint.measureText(title);
        float artistWidth = artist.isEmpty() ? 0 : icon + gap + artistPaint.measureText(artist);
        float titleX = centre ? (WIDTH - titleWidth) / 2f : 60;
        float artistX = centre ? (WIDTH - artistWidth) / 2f : 60;
        if (withCard) {
            float width = Math.max(titleWidth, artistWidth);
            float left = centre ? (WIDTH - width) / 2f : 60;
            Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
            card.setColor(Color.WHITE);
            c.drawRoundRect(new RectF(left - 20, top + 8, left + width + 20,
                    top + mediaHeight(s)), 16, 16, card);
        }
        c.drawText(title, titleX, top + 60, titlePaint);
        if (artist.isEmpty()) return;
        drawAppIcon(c, s.media, (int) artistX, top + 80, icon);
        c.drawText(artist, artistX + icon + gap, top + 114, artistPaint);
    }

    private void drawAppIcon(Canvas c, StatusBarNotification sbn, int x, int y, int size) {
        try {
            Context pkg = mContext.createPackageContextAsUser(sbn.getPackageName(), 0,
                    sbn.getUser());
            Drawable d = sbn.getNotification().getSmallIcon().loadDrawable(pkg);
            if (d != null) {
                d = d.mutate();
                d.setTint(Color.BLACK);
                d.setBounds(x, y, x + size, y + size);
                d.draw(c);
            }
        } catch (Exception e) {
            Slog.w(TAG, "icon of " + sbn.getPackageName() + ": " + e.getMessage());
        }
    }

    private void drawSummary(Canvas c, Paint p, State s, int baseline, boolean withCard,
            Typeface regular) {
        p.setTypeface(regular);
        p.setTextSize(36);
        p.setTextAlign(s.style == STYLE_BIG_CLOCK ? Paint.Align.CENTER : Paint.Align.LEFT);
        float x = s.style == STYLE_BIG_CLOCK ? WIDTH / 2f : 60;
        if (withCard) {
            float w = p.measureText(s.summary);
            float left = s.style == STYLE_BIG_CLOCK ? x - w / 2f : x;
            Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
            card.setColor(Color.WHITE);
            c.drawRoundRect(new RectF(left - 20, baseline - 44, left + w + 20, baseline + 16), 16,
                    16, card);
        }
        c.drawText(s.summary, x, baseline, p);
    }

    private void drawNight(Canvas c, Paint p, State s, Typeface light, Typeface regular) {
        // Crescent moon like stock's sleep image: a black disc cut by a white one.
        float cx = WIDTH / 2f, cy = 640, r = 150;
        Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
        white.setColor(Color.WHITE);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(cx, cy, r, p);
        c.drawCircle(cx - 70, cy - 40, r - 10, white);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(light);
        p.setTextSize(64);
        c.drawText("Good night", WIDTH / 2f, 940, p);
        p.setTypeface(regular);
        p.setTextSize(40);
        c.drawText("Clock resumes at " + s.nightEnd, WIDTH / 2f, 1010, p);
    }

    private void drawNotifications(Canvas c, Paint p, State s, boolean withCard,
            Typeface regular) {
        int count = s.notifications.size();
        String more = s.notificationCount > count ? "+" + (s.notificationCount - count) : null;
        p.setTypeface(regular);
        p.setTextSize(32);
        p.setTextAlign(Paint.Align.LEFT);
        float width = count * ICON_SIZE + (count - 1) * ICON_GAP
                + (more != null ? ICON_GAP + p.measureText(more) : 0);
        float x = (WIDTH - width) / 2f;
        if (withCard) {
            Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
            card.setColor(Color.WHITE);
            c.drawRoundRect(new RectF(x - 20, ICON_TOP - ICON_PAD, x + width + 20,
                    ICON_TOP + ICON_SIZE + ICON_PAD), 16, 16, card);
        }
        for (StatusBarNotification sbn : s.notifications) {
            drawAppIcon(c, sbn, (int) x, ICON_TOP, ICON_SIZE);
            x += ICON_SIZE + ICON_GAP;
        }
        if (more != null) c.drawText(more, x, ICON_TOP + ICON_SIZE * 0.78f, p);
    }

    private void drawStatus(Canvas c, Paint p, State s, Typeface regular, boolean picture) {
        p.setTypeface(regular);
        p.setTextSize(36);
        p.setTextAlign(Paint.Align.LEFT);
        float baseline = 1500;
        String charge = s.charge;
        if (s.alarm != null && charge.equals(NOT_CHARGING)) charge = NOT_CHARGING_SHORT;
        String battery = s.battery + "%" + (charge.isEmpty() ? "" : " · " + charge);
        if (s.alarm != null) {
            // 60 + 76 left of the battery text, 60 right of the alarm, its bell, 24 between them.
            float width = p.measureText(battery) + p.measureText(s.alarm);
            p.setTextSize(36 * Math.min(1, (WIDTH - 60 - 76 - 60 - BELL_SPACE - 24) / width));
        }
        float batteryX = 60;
        float x = batteryX;
        if (picture) {
            Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
            card.setColor(Color.WHITE);
            c.drawRect(0, baseline - 60, WIDTH, HEIGHT, card);
        }
        if (s.battery >= 0) {
            // Battery outline with fill level.
            Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
            outline.setStyle(Paint.Style.STROKE);
            outline.setStrokeWidth(3);
            RectF body = new RectF(x, baseline - 30, x + 56, baseline);
            c.drawRoundRect(body, 5, 5, outline);
            c.drawRect(x + 56, baseline - 21, x + 62, baseline - 9, p);
            c.drawRect(x + 5, baseline - 25, x + 5 + 46 * s.battery / 100f, baseline - 5, p);
            x += 76;
            c.drawText(battery, x, baseline, p);
        }
        if (s.alarm != null) {
            float left = WIDTH - 60 - p.measureText(s.alarm);
            c.drawText(s.alarm, left, baseline, p);
            drawBell(c, p, left - BELL_SPACE, baseline);
        }
    }

    /** Next alarm: a bell, 30 px wide, in the line width of the battery. */
    private static void drawBell(Canvas c, Paint p, float x, float baseline) {
        Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeWidth(3);
        outline.setStrokeJoin(Paint.Join.ROUND);
        Path bell = new Path();
        bell.moveTo(x + 2, baseline - 7);
        bell.cubicTo(x + 6, baseline - 10, x + 6, baseline - 13, x + 6, baseline - 18);
        bell.cubicTo(x + 6, baseline - 25, x + 10, baseline - 29, x + 15, baseline - 29);
        bell.cubicTo(x + 20, baseline - 29, x + 24, baseline - 25, x + 24, baseline - 18);
        bell.cubicTo(x + 24, baseline - 13, x + 24, baseline - 10, x + 28, baseline - 7);
        bell.close();
        c.drawPath(bell, outline);
        c.drawLine(x + 15, baseline - 33, x + 15, baseline - 29, outline);
        c.drawArc(new RectF(x + 10, baseline - 9, x + 20, baseline + 1), 0, 180, true, p);
    }

    private void drawHint(Canvas c, Paint p, Typeface regular, boolean picture) {
        p.setTypeface(regular);
        p.setTextSize(40);
        p.setTextAlign(Paint.Align.CENTER);
        if (picture) {
            Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
            card.setColor(Color.WHITE);
            c.drawRect(0, 1540, WIDTH, HEIGHT, card);
        }
        c.drawText("Press power button to unlock", WIDTH / 2f, 1600, p);
    }

    // ---- output -------------------------------------------------------------------

    // The composer reads the file through the same page cache: no fsync needed.
    private boolean writeImage(Bitmap bmp) {
        mReady = null;
        mFileOnPanel = false;
        if (mPixels == null) mPixels = new int[WIDTH * HEIGHT];
        if (mRaw == null) {
            mRaw = ByteBuffer.allocate(WIDTH * HEIGHT * 2).order(ByteOrder.LITTLE_ENDIAN);
        }
        int[] px = mPixels;
        ByteBuffer buf = mRaw;
        buf.clear();
        bmp.getPixels(px, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
        for (int argb : px) {
            int v = grey(argb);
            buf.putShort((short) (((v >> 3) << 11) | ((v >> 2) << 5) | (v >> 3)));
        }
        try (FileOutputStream out = new FileOutputStream(BITMAP_FILE)) {
            out.write(buf.array());
            return true;
        } catch (IOException e) {
            Slog.e(TAG, "write " + BITMAP_FILE + " failed: " + e.getMessage());
            return false;
        }
    }

    private static boolean commit() {
        try (FileOutputStream out = new FileOutputStream(COMMIT_NODE)) {
            out.write("1".getBytes(StandardCharsets.US_ASCII));
            return true;
        } catch (IOException e) {
            Slog.e(TAG, "commit failed: " + e.getMessage());
            return false;
        }
    }

    private static int grey(int argb) {
        int r = (argb >> 16) & 0xff, g = (argb >> 8) & 0xff, b = argb & 0xff;
        return (r * 299 + g * 587 + b * 114) / 1000;
    }

    // ---- the picture (lock screen wallpaper) ---------------------------------------

    /** Reloads the lock screen wallpaper when it changed (cheap id check otherwise). */
    private void refreshPicture() {
        WallpaperManager wm = mContext.getSystemService(WallpaperManager.class);
        if (wm == null) return;
        int user = ActivityManager.getCurrentUser();
        int id;
        try {
            id = wm.getWallpaperIdForUser(WallpaperManager.FLAG_LOCK, user);
        } catch (RuntimeException e) {
            Slog.w(TAG, "wallpaper id: " + e.getMessage());
            return;
        }
        if (id == mPictureId && user == mPictureUser) return;
        mPictureId = id;
        mPictureUser = user;
        if (mPicture != null) mPicture.recycle();
        mPicture = null;
        if (id < 0) return; // no separate lock screen wallpaper
        try (ParcelFileDescriptor pfd = wm.getWallpaperFile(WallpaperManager.FLAG_LOCK, user)) {
            if (pfd == null) return; // shared with home, or a live wallpaper
            Bitmap src = BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor());
            if (src == null) throw new IOException("cannot decode");
            mPicture = ditherGrey(centreCrop(src));
            src.recycle();
            Slog.i(TAG, "lock picture loaded (wallpaper " + id + ")");
        } catch (IOException | RuntimeException e) {
            Slog.e(TAG, "cannot load lock wallpaper: " + e.getMessage());
        }
    }

    private static Bitmap centreCrop(Bitmap src) {
        float scale = Math.max((float) WIDTH / src.getWidth(), (float) HEIGHT / src.getHeight());
        float w = WIDTH / scale, h = HEIGHT / scale;
        float left = (src.getWidth() - w) / 2f, top = (src.getHeight() - h) / 2f;
        Bitmap out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        c.drawBitmap(src, new Rect((int) left, (int) top, (int) (left + w), (int) (top + h)),
                new Rect(0, 0, WIDTH, HEIGHT), new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    /** Grey with Floyd-Steinberg dithering to the panel's 16 levels. */
    private static Bitmap ditherGrey(Bitmap src) {
        int[] px = new int[WIDTH * HEIGHT];
        src.getPixels(px, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
        src.recycle();
        float[] v = new float[px.length];
        for (int i = 0; i < px.length; i++) v[i] = grey(px[i]);
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int i = y * WIDTH + x;
                float old = Math.max(0, Math.min(255, v[i]));
                int q = Math.round(old / 17f) * 17;
                float err = old - q;
                px[i] = Color.rgb(q, q, q);
                if (x + 1 < WIDTH) v[i + 1] += err * 7 / 16;
                if (y + 1 < HEIGHT) {
                    if (x > 0) v[i + WIDTH - 1] += err * 3 / 16;
                    v[i + WIDTH] += err * 5 / 16;
                    if (x + 1 < WIDTH) v[i + WIDTH + 1] += err / 16;
                }
            }
        }
        Bitmap out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
        return out;
    }

    // ---- settings -----------------------------------------------------------------

    private int getInt(String key, int def) {
        return Settings.System.getIntForUser(mResolver, key, def, UserHandle.USER_SYSTEM);
    }
}
