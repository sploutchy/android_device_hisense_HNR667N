/*
 * Hisense A10 (HNR667N): "E-ink" page in Settings → Display, like stock's E-ink settings.
 * Default display mode (hisense_eink_mode), the apps with their own mode
 * (hisense_eink_app_modes, also set from the panel and the side button), refresh and light
 * options, and links to the side button and lock screen pages.
 * com.hisense.a10.eink.EinkService reads the values.
 */

package com.hisense.a10.einkpanel;

import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class EinkSettingsActivity extends SettingsPage {
    static final String KEY_MODE = "hisense_eink_mode";
    static final String KEY_APP_MODES = "hisense_eink_app_modes";
    private static final String KEY_CLEAR_ON_SWITCH = "hisense_eink_clear_on_switch";
    private static final String KEY_CALL_LIGHT = "hisense_call_light";
    private static final String KEY_AUTO_SMOOTH = "hisense_eink_auto_smooth";
    private static final String KEY_NIGHT_LIGHT = "hisense_light_night";
    private static final String KEY_NIGHT_WARMTH = "hisense_light_night_warmth";
    private static final String KEY_NIGHT_START = "hisense_light_night_start";
    private static final String KEY_NIGHT_END = "hisense_light_night_end";
    private static final String KEY_LUX_OFF = "hisense_light_lux_off";
    // Same defaults as EinkService.
    private static final int NIGHT_WARMTH_DEFAULT = 30;
    private static final int NIGHT_START_DEFAULT = 21 * 60;
    private static final int NIGHT_END_DEFAULT = 7 * 60;
    private static final int[] NIGHT_WARMTHS = {12, 18, 24, 30, 36};
    private static final String[] NIGHT_WARMTH_NAMES = {
        "A little warmer", "Warmer", "Warm", "Very warm", "Warmest",
    };
    private static final int[] LUX_LEVELS = {0, 50, 100, 150, 300, 500};
    /** Same default as EinkService.MODE_DEFAULT. */
    static final int MODE_DEFAULT = 1;
    static final int[] MODES = {3, 1, 6, 9};
    static final String[] MODE_NAMES = {"Clear", "Balanced", "Smooth", "Speed"};
    private static final String[] MODE_SUMMARIES = {
        "Sharpest text, slowest refresh (reading)",
        "Good text, quicker refresh (everyday use)",
        "Faster refresh, some ghosting (scrolling)",
        "Fastest refresh, lowest quality (video)",
    };

    @Override
    protected Fragment createFragment() {
        return new EinkFragment();
    }

    public static final class EinkFragment extends Screen {
        @Override
        protected void build(PreferenceScreen screen) {
            PreferenceCategory modes = category(screen, "Display mode");
            item(modes, "Default display mode",
                    modeName(defaultMode()) + " · for every app without its own mode",
                    this::chooseDefault);

            PreferenceCategory apps = category(screen, "Apps with their own mode");
            Map<String, Integer> map = readAppModes(mResolver);
            if (map.isEmpty()) {
                note(apps, "No app has its own mode. Set one from the e-ink panel or the side "
                        + "button while the app is open.");
            } else {
                PackageManager pm = ctx().getPackageManager();
                for (Map.Entry<String, Integer> e : map.entrySet()) {
                    String pkg = e.getKey();
                    Preference p = item(apps, appLabel(pkg), modeName(e.getValue()),
                            () -> chooseAppMode(pkg));
                    try {
                        p.setIcon(pm.getApplicationIcon(pkg));
                        p.setIconSpaceReserved(true);
                    } catch (PackageManager.NameNotFoundException ignored) {
                        // uninstalled app: name only
                    }
                }
                item(apps, "Reset all apps", "Every app follows the default mode",
                        () -> confirmReset(map.size()));
            }

            PreferenceCategory refresh = category(screen, "Refresh and light");
            toggle(refresh, "Refresh when switching apps",
                    "Full refresh after another app opens, clears ghosting (at most every 6 s)",
                    KEY_CLEAR_ON_SWITCH, 0);
            toggle(refresh, "Smooth for camera and video",
                    "Smooth mode while a camera is in use or a video plays, then back",
                    KEY_AUTO_SMOOTH, 1);
            toggle(refresh, "Light for calls",
                    "Front light at 10 % while a call rings or is active, if the light is off",
                    KEY_CALL_LIGHT, 1);

            PreferenceCategory light = category(screen, "Front light");
            toggle(light, "Warmer light at night",
                    "A warmer front light during the hours below", KEY_NIGHT_LIGHT, 0);
            if (getInt(KEY_NIGHT_LIGHT, 0) != 0) {
                item(light, "From", formatMinutes(getInt(KEY_NIGHT_START, NIGHT_START_DEFAULT)),
                        () -> chooseTime(KEY_NIGHT_START, NIGHT_START_DEFAULT));
                item(light, "Until", formatMinutes(getInt(KEY_NIGHT_END, NIGHT_END_DEFAULT)),
                        () -> chooseTime(KEY_NIGHT_END, NIGHT_END_DEFAULT));
                item(light, "Warmth at night",
                        label(KEY_NIGHT_WARMTH, NIGHT_WARMTH_DEFAULT, NIGHT_WARMTHS,
                                NIGHT_WARMTH_NAMES),
                        () -> choose("Warmth at night", KEY_NIGHT_WARMTH, NIGHT_WARMTH_DEFAULT,
                                NIGHT_WARMTHS, NIGHT_WARMTH_NAMES));
            }
            int lux = getInt(KEY_LUX_OFF, 0);
            item(light, "Off in bright rooms", lux == 0 ? "Never"
                    : "Light off above " + lux + " lux",
                    this::chooseLux);

            PreferenceCategory more = category(screen, "More");
            item(more, "Side button", "Single, double and long press",
                    () -> startActivity(new Intent(ctx(), SideButtonActivity.class)));
            item(more, "Lock screen", "Picture, clock and night mode on the e-ink screen",
                    () -> startActivity(new Intent(ctx(), LockScreenActivity.class)));
        }

        /** Thresholds, plus the current room as a choice (read once from the light sensor). */
        private void chooseLux() {
            android.hardware.SensorManager sm =
                    ctx().getSystemService(android.hardware.SensorManager.class);
            android.hardware.Sensor sensor = sm == null ? null
                    : sm.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT);
            if (sensor == null) {
                showLuxChoice(-1);
                return;
            }
            sm.registerListener(new android.hardware.SensorEventListener() {
                @Override
                public void onSensorChanged(android.hardware.SensorEvent event) {
                    sm.unregisterListener(this);
                    if (getContext() != null) showLuxChoice(Math.round(event.values[0]));
                }

                @Override
                public void onAccuracyChanged(android.hardware.Sensor s, int accuracy) {
                }
            }, sensor, android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
        }

        private void showLuxChoice(int now) {
            boolean withNow = now > 0;
            int n = LUX_LEVELS.length + (withNow ? 1 : 0);
            int[] values = new int[n];
            String[] labels = new String[n];
            for (int i = 0; i < LUX_LEVELS.length; i++) {
                values[i] = LUX_LEVELS[i];
                labels[i] = LUX_LEVELS[i] == 0 ? "Never" : LUX_LEVELS[i] + " lux";
            }
            if (withNow) {
                values[n - 1] = now;
                labels[n - 1] = "This room now (" + now + " lux)";
            }
            choose("Front light off above", KEY_LUX_OFF, 0, values, labels);
        }

        private int defaultMode() {
            return getInt(KEY_MODE, MODE_DEFAULT);
        }

        private String[] modeLabels() {
            String[] labels = new String[MODES.length];
            for (int i = 0; i < MODES.length; i++) {
                labels[i] = MODE_NAMES[i] + "\n" + MODE_SUMMARIES[i];
            }
            return labels;
        }

        private void chooseDefault() {
            new AlertDialog.Builder(ctx())
                    .setTitle("Default display mode")
                    .setSingleChoiceItems(modeLabels(), indexOf(defaultMode()), (d, which) -> {
                        DeviceSettings.putInt(mResolver, KEY_MODE, MODES[which]);
                        d.dismiss();
                        rebuild();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private void chooseAppMode(String pkg) {
            Map<String, Integer> map = readAppModes(mResolver);
            Integer current = map.get(pkg);
            String[] labels = new String[MODES.length + 1];
            labels[0] = "Default (" + modeName(defaultMode()) + ")";
            System.arraycopy(modeLabels(), 0, labels, 1, MODES.length);
            int checked = current == null ? 0 : indexOf(current) + 1;
            new AlertDialog.Builder(ctx())
                    .setTitle(appLabel(pkg))
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        if (which == 0) map.remove(pkg); else map.put(pkg, MODES[which - 1]);
                        writeAppModes(mResolver, map);
                        d.dismiss();
                        rebuild();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private void confirmReset(int count) {
            new AlertDialog.Builder(ctx())
                    .setMessage("Remove the own mode of all " + count + " apps?")
                    .setPositiveButton("Reset", (d, w) -> {
                        writeAppModes(mResolver, new LinkedHashMap<>());
                        rebuild();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private String appLabel(String pkg) {
            try {
                PackageManager pm = ctx().getPackageManager();
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                return pm.getApplicationLabel(ai).toString();
            } catch (PackageManager.NameNotFoundException e) {
                return pkg;
            }
        }
    }

    // ---- shared with the panel ----------------------------------------------------

    private static int indexOf(int mode) {
        for (int i = 0; i < MODES.length; i++) if (MODES[i] == mode) return i;
        return 1; // Balanced
    }

    static String modeName(int mode) {
        for (int i = 0; i < MODES.length; i++) if (MODES[i] == mode) return MODE_NAMES[i];
        return "Mode " + mode;
    }

    static Map<String, Integer> readAppModes(ContentResolver cr) {
        Map<String, Integer> map = new LinkedHashMap<>();
        String raw = DeviceSettings.getString(cr, KEY_APP_MODES);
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

    static void writeAppModes(ContentResolver cr, Map<String, Integer> map) {
        List<String> entries = new ArrayList<>();
        for (Map.Entry<String, Integer> e : map.entrySet()) {
            entries.add(e.getKey() + ":" + e.getValue());
        }
        DeviceSettings.putString(cr, KEY_APP_MODES, String.join(",", entries));
    }
}
