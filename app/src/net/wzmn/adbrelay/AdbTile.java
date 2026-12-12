package net.wzmn.adbrelay;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * A Quick Settings tile: lit only when adb really answers inside the phone (on port 5555, where the computer
 * reaches it), not just when the "USB debugging" switch is on: after a phone restart the switch can be on while
 * nothing listens yet. A tap opens or closes adb (like "Open adb" / "Close adb now"); a long press opens the app.
 */
public final class AdbTile extends TileService {
    private volatile boolean open;

    @Override public void onStartListening() {
        show(open, AdbSwitch.isOn(this));
        check();
    }

    /** Off the main thread: a quick look at the port. */
    private void check() {
        new Thread(() -> {
            boolean listening = RelayService.adbListening();
            boolean sw = AdbSwitch.isOn(this);
            open = listening;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> show(listening, sw));
        }, "tile").start();
    }

    @Override public void onClick() {
        if (!AdbSwitch.canControl(this)) { show(open, AdbSwitch.isOn(this)); return; }
        boolean on = !open;
        try {
            RelayService.adbSwitch(this, on);           // the relay also notes it (opening, hanging up)
        } catch (RuntimeException e) {                  // the app is off: switch it directly
            new Thread(() -> AdbSwitch.set(getApplicationContext(), on, on ? "opened by hand" : "closed by hand")).start();
        }
        Tile t = getQsTile();
        if (t != null) { t.setSubtitle(on ? "Opening…" : "Closing…"); t.updateTile(); }
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::check, 2500);
    }

    private void show(boolean listening, boolean switchOn) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(!AdbSwitch.canControl(this) ? Tile.STATE_UNAVAILABLE
                : listening ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setSubtitle(listening ? "Open" : switchOn ? "Not open yet" : "Closed");
        t.updateTile();
    }
}
