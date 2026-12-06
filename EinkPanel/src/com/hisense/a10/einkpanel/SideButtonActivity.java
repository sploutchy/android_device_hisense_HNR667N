/*
 * Hisense A10 (HNR667N): side button settings, like stock's "Smart Key" page.
 * Writes hisense_key_click / hisense_key_double / hisense_key_long / hisense_key_app,
 * which com.hisense.a10.eink.KeyHandler (system_server) reads on every press.
 */

package com.hisense.a10.einkpanel;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class SideButtonActivity extends Activity {
    static final String[] ACTIONS = {
        "refresh", "panel", "mode_cycle", "clear_smooth", "light_toggle", "screen_switch",
        "page_up", "page_down", "play_pause", "previous", "next", "back",
        "assistant", "app", "none",
    };
    static final String[] ACTION_NAMES = {
        "Refresh screen", "E-ink panel", "Clear/Balanced/Smooth/Speed mode switch",
        "Clear/Smooth mode switch", "Front light on/off", "Switch e-ink / colour screen",
        "Page up", "Page down", "Play/Pause music", "Previous track", "Next track", "Go back",
        "Voice assistant", "Launch app", "None",
    };

    private static final String[][] PRESSES = {
        {"hisense_key_click", "Single press", "refresh"},
        {"hisense_key_double", "Double press", "light_toggle"},
        {"hisense_key_long", "Long press", "panel"},
    };
    private static final String KEY_APP = "hisense_key_app";

    private ContentResolver mResolver;
    private LinearLayout mList;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mResolver = getContentResolver();
        setTitle("Side button");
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
        for (String[] press : PRESSES) {
            String current = get(press[0], press[2]);
            String summary = nameOf(current);
            if ("app".equals(current)) summary += ": " + appLabel(get(KEY_APP, null));
            mList.addView(item(press[1], summary, v -> chooseAction(press)));
        }
        mList.addView(item("App for \"Launch app\"", appLabel(get(KEY_APP, null)),
                v -> chooseApp()));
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

    private String get(String key, String def) {
        String v = Settings.System.getString(mResolver, key);
        return v != null ? v : def;
    }

    private static String nameOf(String action) {
        for (int i = 0; i < ACTIONS.length; i++) {
            if (ACTIONS[i].equals(action)) return ACTION_NAMES[i];
        }
        return action;
    }

    private void chooseAction(String[] press) {
        String current = get(press[0], press[2]);
        int checked = 0;
        for (int i = 0; i < ACTIONS.length; i++) if (ACTIONS[i].equals(current)) checked = i;
        new AlertDialog.Builder(this)
                .setTitle(press[1])
                .setSingleChoiceItems(ACTION_NAMES, checked, (d, which) -> {
                    Settings.System.putString(mResolver, press[0], ACTIONS[which]);
                    d.dismiss();
                    if ("app".equals(ACTIONS[which]) && get(KEY_APP, null) == null) {
                        chooseApp();
                    }
                    rebuild();
                })
                .show();
    }

    private void chooseApp() {
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = new ArrayList<>(pm.queryIntentActivities(main, 0));
        Collections.sort(apps, (a, b) -> a.loadLabel(pm).toString()
                .compareToIgnoreCase(b.loadLabel(pm).toString()));
        String[] labels = new String[apps.size()];
        for (int i = 0; i < apps.size(); i++) labels[i] = apps.get(i).loadLabel(pm).toString();
        new AlertDialog.Builder(this)
                .setTitle("Launch app")
                .setItems(labels, (d, which) -> {
                    Settings.System.putString(mResolver, KEY_APP,
                            apps.get(which).activityInfo.packageName);
                    rebuild();
                })
                .show();
    }

    private String appLabel(String pkg) {
        if (pkg == null) return "not set";
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }
}
