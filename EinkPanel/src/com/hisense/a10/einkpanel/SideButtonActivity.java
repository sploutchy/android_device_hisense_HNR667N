/*
 * Hisense A10 (HNR667N): side button settings, like stock's "Smart Key" page.
 * Writes hisense_key_click / hisense_key_double / hisense_key_long / hisense_key_app,
 * which com.hisense.a10.eink.KeyHandler (system_server) reads on every press.
 */

package com.hisense.a10.einkpanel;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class SideButtonActivity extends SettingsPage {
    static final String[] ACTIONS = {
        "refresh", "panel", "mode_cycle", "clear_smooth", "light_toggle", "screen_switch",
        "flashlight", "airplane", "wifi_hotspot", "page_up", "page_down", "play_pause", "previous", "next",
        "back", "assistant", "app", "none",
    };
    static final String[] ACTION_NAMES = {
        "Refresh screen", "E-ink panel", "Clear/Balanced/Smooth/Speed mode switch",
        "Clear/Smooth mode switch", "Front light on/off", "Switch e-ink / colour screen",
        "Flashlight on/off", "Airplane mode on/off", "Wi-Fi + hotspot on/off", "Page up", "Page down",
        "Play/Pause music", "Previous track", "Next track", "Go back", "Voice assistant", "Launch app", "None",
    };

    private static final String[][] PRESSES = {
        {"hisense_key_click", "Single press", "refresh"},
        {"hisense_key_double", "Double press", "light_toggle"},
        {"hisense_key_long", "Long press", "panel"},
    };
    private static final String KEY_APP = "hisense_key_app";

    @Override
    protected Fragment createFragment() {
        return new SideButtonFragment();
    }

    public static final class SideButtonFragment extends Screen {
        @Override
        protected void build(PreferenceScreen screen) {
            PreferenceCategory presses = category(screen, "Presses");
            for (String[] press : PRESSES) {
                String current = get(press[0], press[2]);
                String summary = nameOf(current);
                if ("app".equals(current)) summary += ": " + appLabel(get(KEY_APP, null));
                item(presses, press[1], summary, () -> chooseAction(press));
            }
            PreferenceCategory app = category(screen, "Launch app");
            String pkg = get(KEY_APP, null);
            Preference p = item(app, "App for \"Launch app\"", appLabel(pkg), this::chooseApp);
            if (pkg != null) {
                try {
                    p.setIcon(ctx().getPackageManager().getApplicationIcon(pkg));
                    p.setIconSpaceReserved(true);
                } catch (PackageManager.NameNotFoundException ignored) {
                }
            }
        }

        private String get(String key, String def) {
            String v = DeviceSettings.getString(mResolver, key);
            return v != null ? v : def;
        }

        private void chooseAction(String[] press) {
            String current = get(press[0], press[2]);
            int checked = 0;
            for (int i = 0; i < ACTIONS.length; i++) if (ACTIONS[i].equals(current)) checked = i;
            new AlertDialog.Builder(ctx())
                    .setTitle(press[1])
                    .setSingleChoiceItems(ACTION_NAMES, checked, (d, which) -> {
                        DeviceSettings.putString(mResolver, press[0], ACTIONS[which]);
                        d.dismiss();
                        if ("app".equals(ACTIONS[which]) && get(KEY_APP, null) == null) {
                            chooseApp();
                        }
                        rebuild();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private void chooseApp() {
            PackageManager pm = ctx().getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> apps = new ArrayList<>(pm.queryIntentActivities(main, 0));
            Collections.sort(apps, (a, b) -> a.loadLabel(pm).toString()
                    .compareToIgnoreCase(b.loadLabel(pm).toString()));
            String[] labels = new String[apps.size()];
            for (int i = 0; i < apps.size(); i++) labels[i] = apps.get(i).loadLabel(pm).toString();
            new AlertDialog.Builder(ctx())
                    .setTitle("Launch app")
                    .setItems(labels, (d, which) -> {
                        DeviceSettings.putString(mResolver, KEY_APP,
                                apps.get(which).activityInfo.packageName);
                        rebuild();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        private String appLabel(String pkg) {
            if (pkg == null) return "Not set";
            try {
                PackageManager pm = ctx().getPackageManager();
                return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
            } catch (PackageManager.NameNotFoundException e) {
                return pkg;
            }
        }
    }

    private static String nameOf(String action) {
        for (int i = 0; i < ACTIONS.length; i++) {
            if (ACTIONS[i].equals(action)) return ACTION_NAMES[i];
        }
        return action;
    }
}
