/*
 * Hisense A10 (HNR667N): e-ink lock screen settings, modelled on stock's
 * "Lock screen style" page. Writes the hisense_lock_* keys (and hisense_poweroff_image) that
 * com.hisense.a10.eink.LockScreen (system_server) reads when the display goes off.
 */

package com.hisense.a10.einkpanel;

import android.app.AlertDialog;
import android.app.WallpaperManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;

public final class LockScreenActivity extends SettingsPage {
    private static final String KEY_STYLE = "hisense_lock_style";
    private static final String KEY_CLOCK = "hisense_lock_clock";
    private static final String KEY_NOTIF = "hisense_lock_notif";
    private static final String KEY_STATUS = "hisense_lock_status";
    private static final String KEY_NIGHT = "hisense_lock_night";
    private static final String KEY_NIGHT_START = "hisense_lock_night_start";
    private static final String KEY_NIGHT_END = "hisense_lock_night_end";
    private static final String KEY_MOON = "hisense_lock_moon";
    private static final String KEY_POWEROFF = "hisense_poweroff_image";
    private static final String KEY_INTERVAL = "hisense_lock_interval";
    private static final String KEY_CLOCK_BG = "hisense_lock_clock_bg";
    private static final String KEY_SUMMARY = "hisense_lock_summary";
    private static final String KEY_MEDIA = "hisense_lock_media";
    private static final int[] INTERVALS = {1, 5, 10};
    private static final String[] INTERVAL_NAMES = {
        "Every minute", "Every 5 minutes (saves battery)", "Every 10 minutes (saves most)",
    };
    private static final int[] CLOCK_BGS = {0, 1, 2};
    private static final String[] CLOCK_BG_NAMES = {"White card", "White fade", "None"};

    private static final String[] STYLES = {
        "Wallpaper lock screen", "Big clock", "Current screen",
    };
    private static final String[] STYLE_SUMMARIES = {
        "Your picture (or white) with clock, notifications and status",
        "A large clock in the middle",
        "Keeps the last screen content (not private)",
    };

    @Override
    protected Fragment createFragment() {
        return new LockScreenFragment();
    }

    public static final class LockScreenFragment extends Screen {
        private ActivityResultLauncher<String[]> mPickPicture;

        @Override
        public void onCreate(Bundle savedInstanceState) {
            // Must be registered before the fragment is started.
            mPickPicture = registerForActivityResult(new ActivityResultContracts.OpenDocument(),
                    uri -> {
                        if (uri != null) setPicture(uri);
                    });
            super.onCreate(savedInstanceState);
        }

        @Override
        protected void build(PreferenceScreen screen) {
            note(screen, "Shown on the e-ink screen while the phone is locked. The screen stays "
                    + "off; the image needs no power. Changes show the next time the screen "
                    + "turns off.");

            int style = getInt(KEY_STYLE, 0);
            if (style < 0 || style >= STYLES.length) style = 0; // e.g. set from adb
            PreferenceCategory lock = category(screen, "Lock screen");
            item(lock, "Lock screen style", STYLES[style], this::chooseStyle);
            if (style != 2) {
                if (style == 0) {
                    toggle(lock, "Clock", "Time and date at the top", KEY_CLOCK, 1);
                    boolean hasPicture = hasLockWallpaper();
                    item(lock, "Picture", hasPicture ? "Lock screen wallpaper (tap to change)"
                            : "None, tap to choose",
                            () -> mPickPicture.launch(new String[] {"image/*"}));
                    if (hasPicture) {
                        item(lock, "Remove picture", "Back to the plain background",
                                this::removePicture);
                        item(lock, "Behind the clock",
                                label(KEY_CLOCK_BG, 0, CLOCK_BGS, CLOCK_BG_NAMES),
                                () -> choose("Behind the clock", KEY_CLOCK_BG, 0, CLOCK_BGS,
                                        CLOCK_BG_NAMES));
                    }
                }
                toggle(lock, "Notifications", "App icons only, no content", KEY_NOTIF, 1);
                toggle(lock, "Now playing", "Title and artist while something plays", KEY_MEDIA, 1);
                toggle(lock, "Status information", "Battery and next alarm at the bottom",
                        KEY_STATUS, 1);
                toggle(lock, "Day summary",
                        "Unlocks and screen time today (counted since midnight or the last "
                                + "restart)", KEY_SUMMARY, 0);
                item(lock, "Clock updates", label(KEY_INTERVAL, 1, INTERVALS, INTERVAL_NAMES),
                        () -> choose("Clock updates", KEY_INTERVAL, 1, INTERVALS,
                                INTERVAL_NAMES));

                PreferenceCategory night = category(screen, "Night");
                toggle(night, "Clock auto sleep",
                        "No clock updates during the night (saves battery)", KEY_NIGHT, 1);
                if (getInt(KEY_NIGHT, 1) != 0) {
                    item(night, "From", formatMinutes(getInt(KEY_NIGHT_START, 22 * 60)),
                            () -> chooseTime(KEY_NIGHT_START, 22 * 60));
                    item(night, "Until", formatMinutes(getInt(KEY_NIGHT_END, 6 * 60)),
                            () -> chooseTime(KEY_NIGHT_END, 6 * 60));
                    toggle(night, "Sleep prompt", "Moon and \"Good night\" during the night",
                            KEY_MOON, 1);
                }
            }

            PreferenceCategory off = category(screen, "Switched off");
            toggle(off, "Picture when switched off",
                    "\"Switched off\" on the e-ink (with your picture, if set) instead of the "
                            + "last screen", KEY_POWEROFF, 1);
        }

        private void chooseStyle() {
            String[] labels = new String[STYLES.length];
            for (int i = 0; i < STYLES.length; i++) {
                labels[i] = STYLES[i] + "\n" + STYLE_SUMMARIES[i];
            }
            new AlertDialog.Builder(ctx())
                    .setTitle("Lock screen style")
                    .setSingleChoiceItems(labels,
                            Math.max(0, Math.min(STYLES.length - 1, getInt(KEY_STYLE, 0))),
                            (d, which) -> {
                                DeviceSettings.putInt(mResolver, KEY_STYLE, which);
                                d.dismiss();
                                rebuild();
                            })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private void removePicture() {
            try {
                WallpaperManager.getInstance(ctx()).clear(WallpaperManager.FLAG_LOCK);
            } catch (java.io.IOException | RuntimeException e) {
                Toast.makeText(ctx(), "Cannot remove: " + e.getMessage(), Toast.LENGTH_LONG)
                        .show();
            }
            rebuild();
        }

        private void setPicture(Uri uri) {
            android.content.Context app = ctx().getApplicationContext();
            Toast.makeText(app, "Setting the picture…", Toast.LENGTH_SHORT).show();
            // The picture becomes Android's lock screen wallpaper: system_server may read that
            // file, but not files in user storage. EinkService converts it to grey.
            new Thread(() -> {
                String error = null;
                try {
                    BitmapFactory.Options bounds = new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
                        BitmapFactory.decodeStream(in, null, bounds);
                    }
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = 1;
                    // Shrink while it still covers the panel, and always below ~4 panels of
                    // pixels: a long panorama never covers the panel but would not fit in
                    // memory at full size.
                    while ((bounds.outWidth / (opts.inSampleSize * 2) >= 824
                                    && bounds.outHeight / (opts.inSampleSize * 2) >= 1648)
                            || (long) (bounds.outWidth / opts.inSampleSize)
                                    * (bounds.outHeight / opts.inSampleSize)
                                    > 4L * 824 * 1648) {
                        opts.inSampleSize *= 2;
                    }
                    Bitmap bmp;
                    try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
                        bmp = BitmapFactory.decodeStream(in, null, opts);
                    }
                    if (bmp == null) throw new java.io.IOException("not an image");
                    WallpaperManager.getInstance(app).setBitmap(bmp, null, true,
                            WallpaperManager.FLAG_LOCK);
                    bmp.recycle();
                } catch (java.io.IOException | RuntimeException e) {
                    error = e.getMessage();
                } catch (OutOfMemoryError e) {
                    error = "picture too large";
                }
                final String err = error;
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                    Toast.makeText(app, err == null ? "Picture set" : "Cannot use it: " + err,
                            Toast.LENGTH_LONG).show();
                    rebuild();
                });
            }).start();
        }

        private boolean hasLockWallpaper() {
            try {
                return WallpaperManager.getInstance(ctx())
                        .getWallpaperId(WallpaperManager.FLAG_LOCK) >= 0;
            } catch (RuntimeException e) {
                return false;
            }
        }
    }
}
