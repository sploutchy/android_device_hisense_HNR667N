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
 *
 * Switched off (like stock's "Display after power off"): at ACTION_SHUTDOWN (not for a
 * restart) the display is turned off, so the composer is in bitmap mode, and a "switched off"
 * image (the lock picture if one is set) is committed. Shutdown waits for the broadcast
 * (goAsync) until the composer has drawn it. The e-ink keeps it without power.
 *
 * Notification icons follow Android's lock screen settings for the user in front: none when
 * "notifications on the lock screen" is off (per user / work profile), none of a paused work
 * profile, and none that are secret (notification or channel lock screen visibility).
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
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.text.format.DateFormat;
import android.util.Slog;
import android.view.Display;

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
    private static final String[] KEYS = {
        KEY_STYLE, KEY_CLOCK, KEY_NOTIF, KEY_STATUS, KEY_NIGHT, KEY_NIGHT_START,
        KEY_NIGHT_END, KEY_MOON,
    };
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

    private final Context mContext;
    private final Handler mHandler;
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

    private final AlarmManager.OnAlarmListener mTick = () -> {
        mTickScheduled = false;
        update(false);
    };

    LockScreen(Context context, Handler handler) {
        mContext = context;
        mHandler = handler;
        mResolver = context.getContentResolver();
    }

    /** Called on the service thread once settings and system services are up. */
    void start() {
        mDisplayManager = mContext.getSystemService(DisplayManager.class);
        mPowerManager = mContext.getSystemService(PowerManager.class);
        mAlarmManager = mContext.getSystemService(AlarmManager.class);
        mWakeLock = mPowerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG);
        mWakeLock.setReferenceCounted(false);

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
        for (String key : KEYS) {
            mResolver.registerContentObserver(Settings.System.getUriFor(key), false, observer,
                    UserHandle.USER_ALL);
        }
    }

    // ---- screen state -----------------------------------------------------------

    private void onDisplayState() {
        Display display = mDisplayManager.getDisplay(Display.DEFAULT_DISPLAY);
        boolean off = display != null && display.getState() == Display.STATE_OFF
                && !mPowerManager.isInteractive();
        if (off == mScreenOff) return;
        mScreenOff = off;
        if (off) {
            mLastKey = null; // the panel showed something else meanwhile: always commit
            update(true);
        } else {
            cancelTick();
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
        mHandler.postDelayed(() -> {
            if (!mScreenOff) return;
            mLastKey = null;
            update(true);
        }, 1000);
    }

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

    private void update(boolean screenJustOff) {
        if (!mScreenOff) return;
        if (mShuttingDown) {
            drawSwitchedOff();
            return;
        }
        int style = getInt(KEY_STYLE, STYLE_WALLPAPER);
        if (style == STYLE_CURRENT) return; // keep the last frame (stock "Current interface")
        mWakeLock.acquire(WAKE_LOCK_MS);
        try {
            if (style == STYLE_WALLPAPER) refreshPicture();
            State s = readState(style);
            if (!s.key.equals(mLastKey)) {
                Bitmap image = render(s);
                try {
                    if (writeImage(image) && commit()) {
                        mLastKey = s.key;
                        Slog.i(TAG, "lock image committed (" + s.key + ")");
                    }
                } finally {
                    image.recycle();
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
        boolean charging;
        String alarm;
        String key;
        long nextUpdate;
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
        boolean notif = getInt(KEY_NOTIF, 1) != 0;
        if (notif) {
            readNotifications(s, user);
            for (StatusBarNotification sbn : s.notifications) {
                key.append('|').append(sbn.getPackageName());
            }
            key.append('|').append(s.notificationCount);
        }
        s.status = getInt(KEY_STATUS, 1) != 0;
        if (s.status) {
            Intent battery = mContext.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) s.battery = level * 100 / scale;
                s.charging = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            }
            AlarmManager.AlarmClockInfo next = mAlarmManager.getNextAlarmClock(user);
            if (next != null) {
                s.alarm = DateFormat.format(is24 ? "EEE HH:mm" : "EEE h:mm a",
                        next.getTriggerTime()).toString();
            }
            key.append('|').append(s.battery).append('|').append(s.charging)
                    .append('|').append(s.alarm);
        }
        // Wallpaper ids count per user.
        s.key = key.append('|').append(style == STYLE_WALLPAPER ? mPictureUser + ":" + mPictureId
                : "").toString();

        if (s.clock || notif || s.status) {
            // Next full minute (also picks up notifications and battery changes).
            Calendar next = (Calendar) now.clone();
            next.set(Calendar.SECOND, 0);
            next.set(Calendar.MILLISECOND, 0);
            next.add(Calendar.MINUTE, 1);
            s.nextUpdate = next.getTimeInMillis();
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
            Set<String> seen = new LinkedHashSet<>();
            for (StatusBarNotification sbn : active) {
                if (sbn.isOngoing() || !sbn.isClearable()) continue;
                Notification n = sbn.getNotification();
                if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                int owner = sbn.getUserId() == UserHandle.USER_ALL ? user : sbn.getUserId();
                if (!users.contains(owner)) continue;
                if (n.visibility == Notification.VISIBILITY_SECRET) continue;
                if (hiddenByChannel(nm, sbn, hideSilent)) continue;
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

    /**
     * The channel is hidden from the lock screen: "Don't show" / secret, minimised, or silent
     * (importance below default, like SystemUI's "not high priority") when silent ones are hidden.
     */
    private static boolean hiddenByChannel(INotificationManager nm, StatusBarNotification sbn,
            boolean hideSilent) {
        String channelId = sbn.getNotification().getChannelId();
        if (channelId == null) return false;
        try {
            NotificationChannel channel = nm.getNotificationChannelForPackage(
                    sbn.getPackageName(), sbn.getUid(), channelId, null, false);
            if (channel == null) return false;
            return channel.getLockscreenVisibility() == Notification.VISIBILITY_SECRET
                    || channel.getImportance() <= NotificationManager.IMPORTANCE_MIN
                    || (hideSilent
                            && channel.getImportance() < NotificationManager.IMPORTANCE_DEFAULT);
        } catch (Exception e) {
            return false;
        }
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

        int y; // bottom of the clock block
        if (s.style == STYLE_BIG_CLOCK) {
            p.setTypeface(light);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(280);
            c.drawText(s.time, WIDTH / 2f, 760, p);
            if (s.ampm != null) {
                float right = WIDTH / 2f + p.measureText(s.time) / 2f;
                p.setTextSize(56);
                p.setTextAlign(Paint.Align.LEFT);
                c.drawText(s.ampm, Math.min(right + 12, WIDTH - p.measureText(s.ampm) - 8), 760, p);
                p.setTextAlign(Paint.Align.CENTER);
            }
            p.setTypeface(regular);
            p.setTextSize(52);
            c.drawText(s.date, WIDTH / 2f, 860, p);
            y = 900;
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
            if (picture) {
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

        if (!s.notifications.isEmpty()) drawNotifications(c, p, s, y + 60, picture, regular);
        if (s.status) drawStatus(c, p, s, regular, picture);
        drawHint(c, p, regular, picture);
        return bmp;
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

    private void drawNotifications(Canvas c, Paint p, State s, int top, boolean picture,
            Typeface regular) {
        int size = 72, gap = 28;
        int count = s.notifications.size();
        String more = s.notificationCount > count ? "+" + (s.notificationCount - count) : null;
        p.setTypeface(regular);
        p.setTextSize(44);
        p.setTextAlign(Paint.Align.LEFT);
        float width = count * size + (count - 1) * gap + (more != null ? gap + p.measureText(more) : 0);
        float x = s.style == STYLE_BIG_CLOCK ? (WIDTH - width) / 2f : 60;
        if (picture) {
            Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
            card.setColor(Color.WHITE);
            c.drawRoundRect(new RectF(x - 24, top - 24, x + width + 24, top + size + 24), 24, 24,
                    card);
        }
        for (StatusBarNotification sbn : s.notifications) {
            try {
                Context pkg = mContext.createPackageContextAsUser(sbn.getPackageName(), 0,
                        sbn.getUser());
                Drawable d = sbn.getNotification().getSmallIcon().loadDrawable(pkg);
                if (d != null) {
                    d = d.mutate();
                    d.setTint(Color.BLACK);
                    d.setBounds((int) x, top, (int) x + size, top + size);
                    d.draw(c);
                }
            } catch (Exception e) {
                Slog.w(TAG, "icon of " + sbn.getPackageName() + ": " + e.getMessage());
            }
            x += size + gap;
        }
        if (more != null) c.drawText(more, x, top + size * 0.75f, p);
    }

    private void drawStatus(Canvas c, Paint p, State s, Typeface regular, boolean picture) {
        p.setTypeface(regular);
        p.setTextSize(36);
        p.setTextAlign(Paint.Align.LEFT);
        float baseline = 1500;
        StringBuilder text = new StringBuilder();
        if (s.battery >= 0) text.append(s.battery).append(" %").append(s.charging ? ", charging" : "");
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
            c.drawText(text.toString(), x, baseline, p);
        }
        if (s.alarm != null) {
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText("Alarm " + s.alarm, WIDTH - 60, baseline, p);
        }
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

    private static boolean writeImage(Bitmap bmp) {
        int[] px = new int[WIDTH * HEIGHT];
        bmp.getPixels(px, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
        ByteBuffer buf = ByteBuffer.allocate(WIDTH * HEIGHT * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int argb : px) {
            int v = grey(argb);
            buf.putShort((short) (((v >> 3) << 11) | ((v >> 2) << 5) | (v >> 3)));
        }
        try (FileOutputStream out = new FileOutputStream(BITMAP_FILE)) {
            out.write(buf.array());
            out.getFD().sync();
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
