/*
 * Hisense A10 (HNR667N): Quick Settings tile "Refresh screen", a full e-ink refresh like the
 * side button's click. The shade is closed first, so the refresh clears what is under it.
 */

package com.hisense.a10.einkpanel;

import android.app.StatusBarManager;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public final class RefreshTile extends TileService {
    private static final String KEY_CLEAR = "hisense_eink_clear";
    /** Time for the shade to close and the e-ink to draw the screen below. */
    private static final long CLEAR_DELAY_MS = 700;

    @Override
    public void onStartListening() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel("Refresh screen");
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_tile_refresh));
        tile.setState(Tile.STATE_INACTIVE);
        tile.updateTile();
    }

    @Override
    public void onClick() {
        StatusBarManager sb = getSystemService(StatusBarManager.class);
        try {
            if (sb != null) sb.collapsePanels();
        } catch (SecurityException e) {
            // Without STATUS_BAR the shade stays open; still refresh instead of crashing.
            android.util.Log.w("EinkPanel", "cannot close the shade", e);
        }
        android.content.ContentResolver cr = getApplicationContext().getContentResolver();
        new Handler(Looper.getMainLooper()).postDelayed(() -> DeviceSettings.putString(cr,
                KEY_CLEAR, Long.toString(System.currentTimeMillis())), CLEAR_DELAY_MS);
    }
}
