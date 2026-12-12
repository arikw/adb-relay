package net.wzmn.adbrelay;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** A Quick Settings tile: adb open or closed, a tap switches it (like "Open adb" / "Close adb now"). */
public final class AdbTile extends TileService {
    @Override public void onStartListening() { show(AdbSwitch.isOn(this)); }

    @Override public void onClick() {
        boolean on = !AdbSwitch.isOn(this);
        if (!AdbSwitch.canControl(this)) { show(!on); return; }
        try {
            RelayService.adbSwitch(this, on);           // the relay also notes it (opening, hanging up)
        } catch (RuntimeException e) {                  // the app is off: switch it directly
            new Thread(() -> AdbSwitch.set(getApplicationContext(), on, on ? "opened by hand" : "closed by hand")).start();
        }
        show(on);
    }

    private void show(boolean on) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(!AdbSwitch.canControl(this) ? Tile.STATE_UNAVAILABLE : on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setSubtitle(on ? "Open" : "Closed");
        t.updateTile();
    }
}
