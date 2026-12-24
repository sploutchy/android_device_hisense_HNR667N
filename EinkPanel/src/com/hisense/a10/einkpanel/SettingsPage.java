/*
 * Hisense A10 (HNR667N): common base of the E-ink, Side button and Lock screen pages, so they
 * look like the rest of Settings (SettingsLib collapsing toolbar + androidx preferences).
 * Preferences are not persisted by androidx: every value lives in the device-wide hisense_*
 * settings (DeviceSettings) that com.hisense.a10.eink reads. Each page rebuilds its screen
 * on resume and after every change, because the panel and the side button change values too.
 * The settings belong to the owner: for other users (guests, secondary users) the pages are
 * read-only. Other apps' overlays are hidden while a page is shown (tapjacking).
 */

package com.hisense.a10.einkpanel;

import android.content.ContentResolver;
import android.content.Context;
import android.os.Bundle;
import android.os.UserManager;
import android.text.format.DateFormat;
import android.view.WindowManager;

import androidx.fragment.app.Fragment;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;

abstract class SettingsPage extends CollapsingToolbarBaseActivity {

    /** The page's content. */
    protected abstract Fragment createFragment();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addSystemFlags(
                WindowManager.LayoutParams.SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(com.android.settingslib.collapsingtoolbar.R.id.content_frame,
                            createFragment())
                    .commit();
        }
    }

    /** A screen built in code from the hisense_* settings. */
    abstract static class Screen extends PreferenceFragmentCompat {
        protected ContentResolver mResolver;

        /** Adds the page's preferences to the (empty) screen. */
        protected abstract void build(PreferenceScreen screen);

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            mResolver = requireContext().getContentResolver();
            rebuild();
        }

        @Override
        public void onResume() {
            super.onResume();
            rebuild();
        }

        protected void rebuild() {
            if (getContext() == null) return;
            // Keep the scroll position across the rebuild (resume, after a change).
            androidx.recyclerview.widget.RecyclerView list = getListView();
            android.os.Parcelable scroll = list != null && list.getLayoutManager() != null
                    ? list.getLayoutManager().onSaveInstanceState() : null;
            PreferenceScreen screen =
                    getPreferenceManager().createPreferenceScreen(requireContext());
            boolean owner = isOwner();
            if (!owner) {
                note(screen, "These settings belong to the phone's owner. Only the owner can "
                        + "change them.");
            }
            build(screen);
            if (!owner) {
                for (int i = 0; i < screen.getPreferenceCount(); i++) {
                    screen.getPreference(i).setEnabled(false);
                }
            }
            setPreferenceScreen(screen);
            if (scroll != null) {
                list.post(() -> {
                    if (list.getLayoutManager() != null) {
                        list.getLayoutManager().onRestoreInstanceState(scroll);
                    }
                });
            }
        }

        protected Context ctx() {
            return requireContext();
        }

        private boolean isOwner() {
            UserManager um = ctx().getSystemService(UserManager.class);
            return um == null || um.isSystemUser();
        }

        protected void chooseTime(String key, int def) {
            int minutes = getInt(key, def);
            new android.app.TimePickerDialog(ctx(), (view, hour, minute) -> {
                DeviceSettings.putInt(mResolver, key, hour * 60 + minute);
                rebuild();
            }, minutes / 60, minutes % 60, DateFormat.is24HourFormat(ctx())).show();
        }

        protected String formatMinutes(int minutes) {
            java.util.Calendar c = java.util.Calendar.getInstance();
            c.set(java.util.Calendar.HOUR_OF_DAY, minutes / 60);
            c.set(java.util.Calendar.MINUTE, minutes % 60);
            return DateFormat.getTimeFormat(ctx()).format(c.getTime());
        }

        /** A single-choice dialog writing values[which] to key. */
        protected void choose(String title, String key, int def, int[] values, String[] labels) {
            int current = getInt(key, def);
            int checked = 0;
            for (int i = 0; i < values.length; i++) if (values[i] == current) checked = i;
            new android.app.AlertDialog.Builder(ctx())
                    .setTitle(title)
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        DeviceSettings.putInt(mResolver, key, values[which]);
                        d.dismiss();
                        rebuild();
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }

        /** The label of the current value of key, from values/labels. */
        protected String label(String key, int def, int[] values, String[] labels) {
            int current = getInt(key, def);
            for (int i = 0; i < values.length; i++) if (values[i] == current) return labels[i];
            return labels[0];
        }

        protected PreferenceCategory category(PreferenceScreen screen, String title) {
            PreferenceCategory c = new PreferenceCategory(ctx());
            c.setTitle(title);
            c.setIconSpaceReserved(false);
            screen.addPreference(c);
            return c;
        }

        protected Preference item(PreferenceGroup group, String title, String summary,
                Runnable onClick) {
            Preference p = new Preference(ctx());
            p.setTitle(title);
            if (summary != null) p.setSummary(summary);
            p.setPersistent(false);
            p.setIconSpaceReserved(false);
            if (onClick != null) {
                p.setOnPreferenceClickListener(pref -> {
                    onClick.run();
                    return true;
                });
            }
            group.addPreference(p);
            return p;
        }

        protected SwitchPreferenceCompat toggle(PreferenceGroup group, String title,
                String summary, String key, int def) {
            SwitchPreferenceCompat s = new SwitchPreferenceCompat(ctx());
            s.setTitle(title);
            s.setSummary(summary);
            s.setPersistent(false);
            s.setIconSpaceReserved(false);
            s.setChecked(DeviceSettings.getInt(mResolver, key, def) != 0);
            s.setOnPreferenceChangeListener((pref, value) -> {
                DeviceSettings.putInt(mResolver, key, Boolean.TRUE.equals(value) ? 1 : 0);
                // Rebuild after the switch has taken the new state (dependent items).
                getListView().post(this::rebuild);
                return true;
            });
            group.addPreference(s);
            return s;
        }

        /** Explanatory text, not clickable. */
        protected Preference note(PreferenceGroup group, String text) {
            Preference p = new Preference(ctx());
            p.setSummary(text);
            p.setSelectable(false);
            p.setPersistent(false);
            p.setIconSpaceReserved(false);
            group.addPreference(p);
            return p;
        }

        protected int getInt(String key, int def) {
            return DeviceSettings.getInt(mResolver, key, def);
        }
    }
}
