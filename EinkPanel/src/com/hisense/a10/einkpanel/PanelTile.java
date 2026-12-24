/*
 * Hisense A10 (HNR667N): Quick Settings tile "E-ink panel", opens the quick panel (modes, light,
 * refresh) that a long press on the side button opens.
 */

package com.hisense.a10.einkpanel;

import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public final class PanelTile extends TileService {
    @Override
    public void onStartListening() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel("E-ink panel");
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_tile_panel));
        tile.setState(Tile.STATE_INACTIVE);
        tile.updateTile();
    }

    @Override
    public void onClick() {
        Intent intent = new Intent(this, PanelActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        // The panel changes device-wide settings: only after unlocking.
        unlockAndRun(() -> startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)));
    }
}
