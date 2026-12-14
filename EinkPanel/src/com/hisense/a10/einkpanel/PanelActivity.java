/*
 * Hisense A10 (HNR667N) e-ink quick panel.
 *
 * Opened by a long press on the side button (com.hisense.a10.eink.KeyHandler),
 * which passes the package of the app in front as extra "package". Modelled on
 * Hisense's stock panel, minus the extra navigation-bar button:
 *
 *   front light:      brightness slider + Off
 *   colour temperature: 1 (cold) .. 36 (warm), Hisense's tables
 *   display mode for the current app: Clear / Balanced / Smooth / Speed
 *   Refresh screen
 *
 * Everything goes through Settings.System keys that EinkService (system_server)
 * observes; the panel itself never touches sysfs.
 */

package com.hisense.a10.einkpanel;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.BrightnessInfo;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.android.settingslib.display.BrightnessUtils;

import java.util.Map;

public final class PanelActivity extends Activity {
    private static final String KEY_MODE = "hisense_eink_mode";
    private static final String KEY_WARMTH = "hisense_light_warmth";
    private static final String KEY_LIGHT_OFF = "hisense_light_off";
    private static final String KEY_CLEAR = "hisense_eink_clear";
    private static final String KEY_APP_ENHANCE = "hisense_eink_app_enhance";
    private static final String KEY_BACK_SCREEN = "hisense_back_screen";

    private static final int[] MODES = {3, 1, 6, 9};
    private static final String[] MODE_NAMES = {"Clear", "Balanced", "Smooth", "Speed"};

    private ContentResolver mResolver;
    private String mPackage;
    private final Button[] mModeButtons = new Button[MODES.length];
    private Button mDefaultModeButton;
    private Button mOffButton;
    private Button mEnhanceButton;
    private Button mColourButton;
    private SeekBar mBrightness;
    private boolean mBrightnessTracking;
    private DisplayManager mDisplayManager;

    // Android's own slider (quick settings) can change the brightness while the panel is
    // open: follow it, like SystemUI's slider does (brightness events from DisplayManager).
    private final DisplayManager.DisplayListener mBrightnessListener =
            new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int displayId) {}
                @Override public void onDisplayRemoved(int displayId) {}
                @Override public void onDisplayChanged(int displayId) {
                    if (displayId == getDisplayId()) syncBrightness();
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mResolver = getContentResolver();
        mPackage = getIntent().getStringExtra("package");

        Window w = getWindow();
        w.setGravity(Gravity.BOTTOM);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        // Full width: drop the dialog decor's own insets.
        w.getDecorView().setPadding(0, 0, 0, 0);

        mDisplayManager = getSystemService(DisplayManager.class);
        setContentView(buildContent());
        refreshState();
    }

    @Override
    protected void onStart() {
        super.onStart();
        mDisplayManager.registerDisplayListener(mBrightnessListener, null,
                DisplayManager.EVENT_TYPE_DISPLAY_BRIGHTNESS);
        syncBrightness();
    }

    @Override
    protected void onStop() {
        mDisplayManager.unregisterDisplayListener(mBrightnessListener);
        super.onStop();
    }

    /** Moves the slider to the current brightness, unless the user is dragging it. */
    private void syncBrightness() {
        if (mBrightness == null || mBrightnessTracking) return;
        BrightnessInfo info = getDisplay().getBrightnessInfo();
        if (info == null) return;
        int pos = BrightnessUtils.convertLinearToGammaFloat(info.brightness,
                info.brightnessMinimum, info.brightnessMaximum);
        if (mBrightness.getProgress() != pos) mBrightness.setProgress(pos);
    }

    // ---- layout ---------------------------------------------------------------

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private View buildContent() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(10), dp(14), dp(10));
        root.setBackground(box(Color.WHITE, 16));

        // Front light
        root.addView(label("Front light"));
        LinearLayout lightRow = row();
        // Same scale and API as Android's brightness slider (SystemUI BrightnessController):
        // perceptual (gamma) slider position, float brightness through DisplayManager. The
        // front light follows the display brightness (EinkService).
        SeekBar brightness = new SeekBar(this);
        mBrightness = brightness;
        brightness.setMax(BrightnessUtils.GAMMA_SPACE_MAX);
        BrightnessInfo info = getDisplay().getBrightnessInfo();
        final float minBrightness = info != null ? info.brightnessMinimum : 0f;
        final float maxBrightness = info != null ? info.brightnessMaximum : 1f;
        final DisplayManager dm = mDisplayManager;
        if (info != null) {
            brightness.setProgress(BrightnessUtils.convertLinearToGammaFloat(
                    info.brightness, minBrightness, maxBrightness));
        }
        brightness.setOnSeekBarChangeListener(new SimpleSeekListener() {
            private float toLinear(int progress) {
                return BrightnessUtils.convertGammaToLinearFloat(progress, minBrightness,
                        maxBrightness);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                mBrightnessTracking = true;
            }

            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) dm.setTemporaryBrightness(getDisplayId(), toLinear(progress));
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                mBrightnessTracking = false;
                Settings.System.putInt(mResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                dm.setBrightness(getDisplayId(), toLinear(bar.getProgress()));
                DeviceSettings.putInt(mResolver, KEY_LIGHT_OFF, 0);
                refreshState();
            }
        });
        lightRow.addView(brightness, weighted());
        mOffButton = button("Off", v -> {
            boolean off = DeviceSettings.getInt(mResolver, KEY_LIGHT_OFF, 0) != 0;
            DeviceSettings.putInt(mResolver, KEY_LIGHT_OFF, off ? 0 : 1);
            refreshState();
        });
        mOffButton.setMinWidth(dp(84));
        mOffButton.setMinimumWidth(dp(84));
        lightRow.addView(mOffButton);
        root.addView(lightRow);

        // Colour temperature
        root.addView(label("Colour temperature (cold → warm)"));
        SeekBar warmth = new SeekBar(this);
        warmth.setMax(35);
        warmth.setProgress(DeviceSettings.getInt(mResolver, KEY_WARMTH, 1) - 1);
        warmth.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                DeviceSettings.putInt(mResolver, KEY_WARMTH, bar.getProgress() + 1);
            }
        });
        root.addView(warmth);

        root.addView(divider());

        // Display mode for the app in front
        root.addView(label("Display mode for " + appLabel()));
        LinearLayout modeRow = row();
        for (int i = 0; i < MODES.length; i++) {
            final int mode = MODES[i];
            mModeButtons[i] = button(MODE_NAMES[i], v -> {
                setMode(mode);
                refreshState();
            });
            modeRow.addView(mModeButtons[i], weighted());
        }
        // "Default": drop the app's own mode, so it follows Settings > Display > E-ink.
        if (mPackage != null) {
            mDefaultModeButton = button("Default", v -> {
                setMode(0);
                refreshState();
            });
            modeRow.addView(mDefaultModeButton, weighted());
        }
        root.addView(modeRow);

        // Display effect enhancement (stock: only effective in Balanced and Smooth)
        if (mPackage != null) {
            mEnhanceButton = button("Enhance edges (Balanced & Smooth)", v -> {
                toggleListed(KEY_APP_ENHANCE);
                refreshState();
            });
            root.addView(mEnhanceButton);
        }

        root.addView(divider());

        // Refresh screen / settings
        LinearLayout bottom = row();
        bottom.addView(button("Refresh screen", v -> {
            DeviceSettings.putString(mResolver, KEY_CLEAR,
                    Long.toString(System.currentTimeMillis()));
            finish();
        }), weighted());
        mColourButton = button("Colour screen", v -> {
            boolean on = DeviceSettings.getInt(mResolver, KEY_BACK_SCREEN, 0) != 0;
            DeviceSettings.putInt(mResolver, KEY_BACK_SCREEN, on ? 0 : 1);
            finish();
        });
        bottom.addView(mColourButton, weighted());
        bottom.addView(button("E-ink settings", v -> {
            startActivity(new android.content.Intent(this, EinkSettingsActivity.class));
            finish();
        }), weighted());
        root.addView(bottom);

        LinearLayout outer = new LinearLayout(this);
        outer.setPadding(dp(8), dp(6), dp(8), dp(8));
        outer.addView(root, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return outer;
    }

    private GradientDrawable box(int fill, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(2), Color.BLACK);
        return d;
    }

    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.BLACK);
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(0, dp(8), 0, dp(4));
        return t;
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private LinearLayout.LayoutParams weighted() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(2), dp(3), dp(2), dp(3));
        return lp;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(Color.BLACK);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.setMargins(0, dp(8), 0, dp(2));
        v.setLayoutParams(lp);
        return v;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(40));
        b.setMinimumHeight(dp(40));
        b.setPadding(dp(2), 0, dp(2), 0);
        b.setStateListAnimator(null);
        b.setOnClickListener(l);
        style(b, false);
        return b;
    }

    private void style(Button b, boolean selected) {
        b.setTextColor(selected ? Color.WHITE : Color.BLACK);
        b.setBackground(box(selected ? Color.BLACK : Color.WHITE, 10));
    }

    private String appLabel() {
        if (mPackage == null) return "all apps";
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(mPackage, 0);
            return pm.getApplicationLabel(ai).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return mPackage;
        }
    }

    // ---- state ----------------------------------------------------------------

    /** The app's own mode, or 0 when it follows the default. */
    private int ownMode() {
        if (mPackage == null) return 0;
        Integer m = EinkSettingsActivity.readAppModes(mResolver).get(mPackage);
        return m != null ? m : 0;
    }

    private int currentMode() {
        int own = ownMode();
        if (own != 0) return own;
        return DeviceSettings.getInt(mResolver, KEY_MODE, EinkSettingsActivity.MODE_DEFAULT);
    }

    /** mode 0 = follow the default (removes the app's own mode). */
    private void setMode(int mode) {
        if (mPackage == null) {
            if (mode != 0) DeviceSettings.putInt(mResolver, KEY_MODE, mode);
            return;
        }
        Map<String, Integer> map = EinkSettingsActivity.readAppModes(mResolver);
        if (mode == 0) map.remove(mPackage); else map.put(mPackage, mode);
        EinkSettingsActivity.writeAppModes(mResolver, map);
    }

    /** The app in front is in the package list stored under key. */
    private boolean isListed(String key) {
        String raw = DeviceSettings.getString(mResolver, key);
        if (raw == null || mPackage == null) return false;
        for (String p : raw.split(",")) if (mPackage.equals(p.trim())) return true;
        return false;
    }

    private void toggleListed(String key) {
        String raw = DeviceSettings.getString(mResolver, key);
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
        if (raw != null) for (String p : raw.split(",")) if (!p.trim().isEmpty()) set.add(p.trim());
        if (!set.remove(mPackage)) set.add(mPackage);
        DeviceSettings.putString(mResolver, key, String.join(",", set));
    }

    private void refreshState() {
        // Following the default: "Default" is highlighted, not the mode it currently means.
        int own = ownMode();
        int mode = mPackage == null ? currentMode() : own;
        for (int i = 0; i < MODES.length; i++) style(mModeButtons[i], MODES[i] == mode);
        if (mDefaultModeButton != null) style(mDefaultModeButton, own == 0);
        style(mOffButton, DeviceSettings.getInt(mResolver, KEY_LIGHT_OFF, 0) != 0);
        if (mEnhanceButton != null) style(mEnhanceButton, isListed(KEY_APP_ENHANCE));
        if (mColourButton != null) {
            style(mColourButton, DeviceSettings.getInt(mResolver, KEY_BACK_SCREEN, 0) != 0);
        }
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {}
        @Override public void onStartTrackingTouch(SeekBar bar) {}
    }
}
