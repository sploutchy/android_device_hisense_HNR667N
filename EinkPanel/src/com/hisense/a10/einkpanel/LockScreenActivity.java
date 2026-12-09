/*
 * Hisense A10 (HNR667N): e-ink lock screen settings, modelled on stock's
 * "Lock screen style" page. Writes the hisense_lock_* keys that
 * com.hisense.a10.eink.LockScreen (system_server) reads when the display goes off.
 */

package com.hisense.a10.einkpanel;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.app.WallpaperManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.widget.Toast;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

public final class LockScreenActivity extends Activity {
    private static final String KEY_STYLE = "hisense_lock_style";
    private static final String KEY_CLOCK = "hisense_lock_clock";
    private static final String KEY_NOTIF = "hisense_lock_notif";
    private static final String KEY_STATUS = "hisense_lock_status";
    private static final String KEY_NIGHT = "hisense_lock_night";
    private static final String KEY_NIGHT_START = "hisense_lock_night_start";
    private static final String KEY_NIGHT_END = "hisense_lock_night_end";
    private static final String KEY_MOON = "hisense_lock_moon";

    private static final String[] STYLES = {
        "Wallpaper lock screen", "Big clock", "Current screen",
    };
    private static final String[] STYLE_SUMMARIES = {
        "Your picture (or white) with clock, notifications and status",
        "A large clock in the middle",
        "Keeps the last screen content (not private)",
    };
    private static final int REQUEST_PICTURE = 1;

    private ContentResolver mResolver;
    private LinearLayout mList;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mResolver = getContentResolver();
        setTitle("E-ink lock screen");
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        mList = new LinearLayout(this);
        mList.setOrientation(LinearLayout.VERTICAL);
        mList.setPadding(dp(20), dp(12), dp(20), dp(12));
        scroll.addView(mList);
        setContentView(scroll);
        rebuild();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void rebuild() {
        mList.removeAllViews();
        mList.addView(note("Shown on the e-ink screen while the phone is locked. "
                + "The screen stays off; the image needs no power."));

        int style = getInt(KEY_STYLE, 0);
        if (style < 0 || style >= STYLES.length) style = 0; // e.g. set from adb
        mList.addView(header("Lock screen"));
        mList.addView(item("Lock screen style", STYLES[style], v -> chooseStyle()));
        if (style == 2) return;

        if (style == 0) {
            mList.addView(toggle("Clock", "Time and date at the top", KEY_CLOCK, 1));
            boolean hasPicture = hasLockWallpaper();
            mList.addView(item("Picture", hasPicture
                    ? "Lock screen wallpaper (tap to change)" : "None (white), tap to choose",
                    v -> choosePicture()));
            if (hasPicture) {
                mList.addView(item("Remove picture", "Back to a white background", v -> {
                    try {
                        WallpaperManager.getInstance(this).clear(WallpaperManager.FLAG_LOCK);
                    } catch (java.io.IOException | RuntimeException e) {
                        Toast.makeText(this, "Cannot remove: " + e.getMessage(),
                                Toast.LENGTH_LONG).show();
                    }
                    rebuild();
                }));
            }
        }
        mList.addView(toggle("Notifications", "App icons only, no content", KEY_NOTIF, 1));
        mList.addView(toggle("Status information", "Battery and next alarm at the bottom",
                KEY_STATUS, 1));

        mList.addView(header("Night"));
        mList.addView(toggle("Clock auto sleep",
                "No clock updates during the night (saves battery)", KEY_NIGHT, 1));
        if (getInt(KEY_NIGHT, 1) != 0) {
            mList.addView(item("From", formatMinutes(getInt(KEY_NIGHT_START, 22 * 60)),
                    v -> chooseTime(KEY_NIGHT_START, 22 * 60)));
            mList.addView(item("Until", formatMinutes(getInt(KEY_NIGHT_END, 6 * 60)),
                    v -> chooseTime(KEY_NIGHT_END, 6 * 60)));
            mList.addView(toggle("Sleep prompt", "Moon and \"Good night\" during the night",
                    KEY_MOON, 1));
        }
        mList.addView(note("Changes show the next time the screen turns off."));
    }

    // ---- items ------------------------------------------------------------------

    private TextView note(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(Color.BLACK);
        t.setPadding(0, dp(8), 0, dp(8));
        return t;
    }

    private TextView header(String text) {
        TextView t = new TextView(this);
        t.setText(text.toUpperCase(Locale.getDefault()));
        t.setTextSize(14);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Color.BLACK);
        t.setPadding(0, dp(18), 0, dp(4));
        return t;
    }

    private View item(String title, String summary, View.OnClickListener l) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(14), 0, dp(14));
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(20);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Color.BLACK);
        TextView s = new TextView(this);
        s.setText(summary);
        s.setTextSize(16);
        s.setTextColor(Color.BLACK);
        box.addView(t);
        box.addView(s);
        box.setOnClickListener(l);
        return box;
    }

    private View toggle(String title, String summary, String key, int def) {
        boolean on = getInt(key, def) != 0;
        return item(title, (on ? "On" : "Off") + " · " + summary, v -> {
            DeviceSettings.putInt(mResolver, key, on ? 0 : 1);
            rebuild();
        });
    }

    // ---- dialogs ----------------------------------------------------------------

    private void chooseStyle() {
        String[] labels = new String[STYLES.length];
        for (int i = 0; i < STYLES.length; i++) labels[i] = STYLES[i] + "\n" + STYLE_SUMMARIES[i];
        new AlertDialog.Builder(this)
                .setTitle("Lock screen style")
                .setSingleChoiceItems(labels,
                        Math.max(0, Math.min(STYLES.length - 1, getInt(KEY_STYLE, 0))),
                        (d, which) -> {
                    DeviceSettings.putInt(mResolver, KEY_STYLE, which);
                    d.dismiss();
                    rebuild();
                })
                .show();
    }

    private void choosePicture() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*");
        startActivityForResult(pick, REQUEST_PICTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_PICTURE || resultCode != RESULT_OK || data == null
                || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        Toast.makeText(this, "Setting the picture…", Toast.LENGTH_SHORT).show();
        // The picture becomes Android's lock screen wallpaper: system_server may read that
        // file, but not files in user storage. EinkService converts it to grey.
        new Thread(() -> {
            String error = null;
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                    BitmapFactory.decodeStream(in, null, bounds);
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = 1;
                while (bounds.outWidth / (opts.inSampleSize * 2) >= 824
                        && bounds.outHeight / (opts.inSampleSize * 2) >= 1648) {
                    opts.inSampleSize *= 2;
                }
                Bitmap bmp;
                try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                    bmp = BitmapFactory.decodeStream(in, null, opts);
                }
                if (bmp == null) throw new java.io.IOException("not an image");
                WallpaperManager.getInstance(this).setBitmap(bmp, null, true,
                        WallpaperManager.FLAG_LOCK);
                bmp.recycle();
            } catch (java.io.IOException | RuntimeException e) {
                error = e.getMessage();
            }
            final String err = error;
            runOnUiThread(() -> {
                Toast.makeText(this, err == null ? "Picture set" : "Cannot use it: " + err,
                        Toast.LENGTH_LONG).show();
                rebuild();
            });
        }).start();
    }

    private boolean hasLockWallpaper() {
        try {
            return WallpaperManager.getInstance(this).getWallpaperId(WallpaperManager.FLAG_LOCK)
                    >= 0;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void chooseTime(String key, int def) {
        int minutes = getInt(key, def);
        new TimePickerDialog(this, (view, hour, minute) -> {
            DeviceSettings.putInt(mResolver, key, hour * 60 + minute);
            rebuild();
        }, minutes / 60, minutes % 60, DateFormat.is24HourFormat(this)).show();
    }

    private String formatMinutes(int minutes) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, minutes / 60);
        c.set(java.util.Calendar.MINUTE, minutes % 60);
        return DateFormat.getTimeFormat(this).format(c.getTime());
    }

    private int getInt(String key, int def) {
        return DeviceSettings.getInt(mResolver, key, def);
    }
}
