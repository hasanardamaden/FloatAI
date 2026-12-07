package com.floatai.app;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tiles. Each one opens the invisible LaunchActivity (which also closes the panel). */
public final class Tiles {

    private Tiles() { }

    static void launch(TileService ts, String act, int requestCode) {
        Intent i = new Intent(ts, LaunchActivity.class);
        i.putExtra(OverlayService.EXTRA_ACT, act);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 34) {
            PendingIntent pi = PendingIntent.getActivity(ts, requestCode, i,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            ts.startActivityAndCollapse(pi);
        } else {
            //noinspection deprecation
            ts.startActivityAndCollapse(i);
        }
    }

    static void inactive(TileService ts) {
        Tile t = ts.getQsTile();
        if (t == null) return;
        t.setState(Tile.STATE_INACTIVE);
        t.updateTile();
    }

    /** Show / hide the floating Gemini window. */
    public static class Toggle extends TileService {
        @Override public void onStartListening() { inactive(this); }
        @Override public void onClick() { launch(this, OverlayService.ACT_TOGGLE, 1); }
    }

    /** Screenshot straight into Gemini. */
    public static class Shot extends TileService {
        @Override public void onStartListening() { inactive(this); }
        @Override public void onClick() { launch(this, OverlayService.ACT_SHOT, 2); }
    }

    /** Crop a part of the screen into Gemini. */
    public static class Crop extends TileService {
        @Override public void onStartListening() { inactive(this); }
        @Override public void onClick() { launch(this, OverlayService.ACT_CROP, 3); }
    }
}
