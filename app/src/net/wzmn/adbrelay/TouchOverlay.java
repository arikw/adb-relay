package net.wzmn.adbrelay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shows on the phone's screen where the computer taps and swipes, like Android's "Show taps" (which shows only
 * real fingers, not `input` commands). The computer's shell commands pass through the app (AdbSniffer); each
 * `input tap / swipe / draganddrop / motionevent` becomes a grey spot, and keys and typed text a short label.
 * The see-through layer exists only while something is drawn, and goes away when the call ends.
 * Needs "Display over other apps"; the owner can switch it off in Settings.
 */
final class TouchOverlay {
    static final String PREF_SHOW = "show_taps";

    private static Context app;
    private static Handler main;
    private static Layer layer;

    static void init(Context c) {
        if (app != null) return;
        app = c.getApplicationContext();
        main = new Handler(Looper.getMainLooper());
    }

    static boolean wanted(Context c) { return RelayService.prefs(c).getBoolean(PREF_SHOW, true); }
    static boolean allowed(Context c) { return Settings.canDrawOverlays(c); }

    /** A shell command the computer ran: draws its touches, if any. Any thread. */
    static void onShell(String cmd) {
        Context c = app;
        if (c == null || cmd == null || !cmd.contains("input")) return;
        if (!wanted(c) || !allowed(c)) return;
        List<Event> evs = parse(cmd);
        if (evs.isEmpty()) return;
        main.post(() -> {
            try {
                if (layer == null) {
                    layer = new Layer(c);
                    if (capturing > 0) layer.setVisibility(View.INVISIBLE);
                    c.getSystemService(WindowManager.class).addView(layer, params());
                }
                layer.add(evs);
            } catch (Exception e) {
                layer = null;               // permission taken away, or the window refused: draw nothing
            }
        });
    }

    /**
     * A screenshot command finished (its stream closed, so the picture is already taken and the flash can't end up
     * in it): like the phone's own screenshot, a white flash, the shutter sound, and the screen shrinking into a
     * corner (no note: the picture says it). Any thread.
     */
    /** Screenshots running now: while any is, the layer is hidden, so nothing of ours ends up in the picture. */
    private static int capturing;

    /** A screenshot command is starting: hide the layer at once (it runs before the picture is taken). Any thread. */
    static void onScreenshotStart() {
        if (main == null) return;
        main.post(() -> {
            capturing++;
            if (layer != null) layer.setVisibility(View.INVISIBLE);
        });
    }

    private static android.graphics.Bitmap decode(byte[] png, int sample) {
        if (png == null || png.length <= 8) return null;
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = sample;
            return android.graphics.BitmapFactory.decodeByteArray(png, 0, png.length, o);
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * The screenshot was just taken (its first bytes are on their way to the computer, or it was saved to a file):
     * the flash and the shutter sound now, at that moment. The small picture follows when it has arrived. Any thread.
     */
    static void onScreenshotTaken(String project) {
        Context c = app;
        if (main == null) return;
        main.post(() -> {
            capturing = Math.max(0, capturing - 1);
            if (capturing == 0 && layer != null) layer.setVisibility(View.VISIBLE);
            if (c == null || !wanted(c) || !allowed(c) || !ensureLayer(c)) return;
            layer.flashNow();
            shutter();
        });
    }

    /**
     * The picture reached the computer (or never will: png null): the screen shrinks into the corner, with the
     * picture in it when there is one, and the name of who took it. Any thread.
     */
    static void onScreenshotPicture(byte[] png, String project) {
        Context c = app;
        CommandLog.screenshot(project, decode(png, 2));  // in the Commands tab, whether or not it's shown on screen
        android.graphics.Bitmap shown = decode(png, 3);   // the picture itself, made small
        if (main == null || c == null || !wanted(c) || !allowed(c)) return;
        main.post(() -> { if (ensureLayer(c)) layer.showShot(shown, project); });
    }

    private static boolean ensureLayer(Context c) {
        try {
            if (layer == null) {
                layer = new Layer(c);
                if (capturing > 0) layer.setVisibility(View.INVISIBLE);
                c.getSystemService(WindowManager.class).addView(layer, params());
            }
            return true;
        } catch (Exception e) {
            layer = null;
            return false;
        }
    }

    private static android.media.MediaActionSound sound;

    /** The camera's shutter click, the sound the phone makes for its own screenshots (follows the phone's sound settings). */
    private static void shutter() {
        if (sound == null) {
            sound = new android.media.MediaActionSound();
            sound.load(android.media.MediaActionSound.SHUTTER_CLICK);
        }
        sound.play(android.media.MediaActionSound.SHUTTER_CLICK);
    }

    /** The call ended (or the owner switched it off): take the layer away now. Any thread. */
    static void clear() {
        if (main != null) main.post(() -> { capturing = 0; remove(); });
    }

    private static void remove() {
        Layer l = layer;
        layer = null;
        if (l == null) return;
        try { app.getSystemService(WindowManager.class).removeView(l); } catch (Exception ignored) { }
    }

    private static WindowManager.LayoutParams params() {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        // Android lets touches pass through another app's layer only if it is at most 80% opaque.
        lp.alpha = 0.8f;
        lp.setTitle("adb-relay taps");
        return lp;
    }

    // ---------------- what to draw ----------------

    static final int TOUCH = 0, DOWN = 1, MOVE = 2, UP = 3, LABEL = 4;

    /** One thing to show, `at` ms after the command arrived. */
    static final class Event {
        final int kind;
        final long at, hold, move;     // TOUCH: pressed for `hold` ms, then moving for `move` ms
        final float x1, y1, x2, y2;
        final String text;
        Event(int kind, long at, long hold, long move, float x1, float y1, float x2, float y2, String text) {
            this.kind = kind; this.at = at; this.hold = hold; this.move = move;
            this.x1 = x1; this.y1 = y1; this.x2 = x2; this.y2 = y2; this.text = text;
        }
    }

    private static final String SOURCES = "touchscreen|touchpad|touchnavigation|stylus|mouse|keyboard|dpad|gamepad"
            + "|trackball|joystick|rotaryencoder";
    private static final Pattern STEP = Pattern.compile(
            "\\binput(?:\\s+-d\\s+-?\\d+)?(?:\\s+(?:" + SOURCES + "))?(?:\\s+-d\\s+-?\\d+)?"
                    + "\\s+(tap|swipe|draganddrop|motionevent|keyevent|text)([^;&|\\n]*)"
                    + "|\\bsleep\\s+(\\d+(?:\\.\\d+)?)");
    /** Starting `input` takes a moment; spots line up better with the real touch with this much delay. */
    private static final long START_MS = 150;

    static List<Event> parse(String cmd) {
        List<Event> out = new ArrayList<>();
        long t = 0;
        Matcher m = STEP.matcher(cmd);
        while (m.find()) {
            if (m.group(3) != null) {
                try { t += (long) (Double.parseDouble(m.group(3)) * 1000); } catch (NumberFormatException ignored) { }
                continue;
            }
            String what = m.group(1);
            String[] a = m.group(2).trim().isEmpty() ? new String[0] : m.group(2).trim().split("\\s+");
            t += START_MS;
            try {
                switch (what) {
                    case "tap":
                        if (a.length < 2) break;
                        out.add(new Event(TOUCH, t, 60, 0, f(a[0]), f(a[1]), f(a[0]), f(a[1]), null));
                        t += 60;
                        break;
                    case "swipe": {
                        if (a.length < 4) break;
                        long d = a.length > 4 ? Math.max(0, Long.parseLong(a[4])) : 300;
                        boolean still = f(a[0]) == f(a[2]) && f(a[1]) == f(a[3]);   // a long press
                        out.add(new Event(TOUCH, t, still ? d : 0, still ? 0 : d,
                                f(a[0]), f(a[1]), f(a[2]), f(a[3]), null));
                        t += d;
                        break;
                    }
                    case "draganddrop": {
                        if (a.length < 4) break;
                        long d = a.length > 4 ? Math.max(0, Long.parseLong(a[4])) : 300;
                        long press = 600;   // a long press picks the item up first
                        out.add(new Event(TOUCH, t, press, d, f(a[0]), f(a[1]), f(a[2]), f(a[3]), null));
                        t += press + d;
                        break;
                    }
                    case "motionevent": {
                        if (a.length < 1) break;
                        String act = a[0].toUpperCase();
                        float x = a.length > 2 ? f(a[1]) : 0, y = a.length > 2 ? f(a[2]) : 0;
                        int k = act.equals("DOWN") ? DOWN : act.equals("MOVE") ? MOVE
                                : act.equals("UP") || act.equals("CANCEL") ? UP : -1;
                        if (k >= 0) out.add(new Event(k, t, 0, 0, x, y, x, y, null));
                        break;
                    }
                    case "keyevent": {
                        StringBuilder keys = new StringBuilder();
                        for (int i = 0; i < a.length; i++) {
                            if (a[i].equals("--duration")) { i++; continue; }
                            if (a[i].startsWith("-")) continue;     // --longpress, --doubletap
                            if (keys.length() > 0) keys.append(", ");
                            keys.append(keyName(a[i]));
                        }
                        if (keys.length() > 0) out.add(new Event(LABEL, t, 0, 0, 0, 0, 0, 0, "Key: " + keys));
                        break;
                    }
                    case "text": {
                        String s = String.join(" ", a).replaceAll("^['\"]|['\"]$", "").replace("%s", " ");
                        if (s.length() > 40) s = s.substring(0, 40) + "…";
                        if (!s.isEmpty()) out.add(new Event(LABEL, t, 0, 0, 0, 0, 0, 0, "Typing: " + s));
                        break;
                    }
                }
            } catch (NumberFormatException ignored) {
                // not coordinates we understand: show nothing for it
            }
        }
        return out;
    }

    private static float f(String s) { return Float.parseFloat(s); }

    private static String keyName(String k) {
        String n = k.startsWith("KEYCODE_") ? k.substring(8) : k;
        switch (n) {
            case "3": return "HOME";
            case "4": return "BACK";
            case "24": return "VOLUME_UP";
            case "25": return "VOLUME_DOWN";
            case "26": return "POWER";
            case "61": return "TAB";
            case "66": return "ENTER";
            case "67": return "DEL";
            case "82": return "MENU";
            case "187": return "APP_SWITCH";
            case "224": return "WAKEUP";
            case "223": return "SLEEP";
            default: return n;
        }
    }

    // ---------------- the layer ----------------

    // A circle stays LINGER_MS after the finger lifts (so it can be seen), then fades over FADE_MS.
    private static final long LINGER_MS = 700, FADE_MS = 400, LABEL_MS = 1500, LIVE_MAX_MS = 15_000;

    private static final class Spot {
        final long start, hold, move;   // ends at start + hold + move, unless live
        final float x1, y1, x2, y2;
        boolean motion, live;           // motionevent: drawn at (lx, ly); live until UP
        float lx, ly;
        long end;
        Spot(long start, long hold, long move, float x1, float y1, float x2, float y2) {
            this.start = start; this.hold = hold; this.move = move;
            this.x1 = x1; this.y1 = y1; this.x2 = x2; this.y2 = y2;
            this.end = start + hold + move;
        }
    }

    private static final class Label {
        final long start; final String text;
        Label(long start, String text) { this.start = start; this.text = text; }
    }

    private static final class Pending {
        final long at; final Event e;
        Pending(long at, Event e) { this.at = at; this.e = e; }
    }

    private static final class Layer extends View {
        private final List<Spot> spots = new ArrayList<>();
        private final List<Label> labels = new ArrayList<>();
        private final List<Pending> pending = new ArrayList<>();   // motionevents wait for their time
        private Spot live;
        private long flashAt = -1;
        private final Paint white = new Paint(), frame = new Paint(Paint.ANTI_ALIAS_FLAG),
                frameFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        // The flash rises for UP ms and fades until FLASH_MS; meanwhile the screen's outline shrinks into the bottom
        // left corner (SHRINK_MS), stays there, and fades out by SHOT_MS.
        private static final long UP = 90, FLASH_MS = 600, SHRINK_MS = 650, SHOT_MS = 2200;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG), words = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float radius, dp;
        private final int[] loc = new int[2];

        Layer(Context c) {
            super(c);
            dp = c.getResources().getDisplayMetrics().density;
            radius = 16 * dp;
            fill.setColor(Color.argb(150, 230, 230, 230));
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(1.5f * dp);
            ring.setColor(Color.argb(150, 60, 60, 60));
            chip.setColor(Color.argb(220, 32, 33, 36));
            words.setColor(Color.WHITE);
            words.setTextSize(14 * c.getResources().getDisplayMetrics().scaledDensity);
        }

        private android.graphics.Bitmap pic;
        private final Paint picPaint = new Paint(Paint.FILTER_BITMAP_FLAG);

        private String shotBy;
        private final Paint tagPaint = new Paint(Paint.ANTI_ALIAS_FLAG), tagText = new Paint(Paint.ANTI_ALIAS_FLAG);

        private long shotAt = -1;        // when the screen started shrinking into the corner

        void flashNow() {
            flashAt = SystemClock.uptimeMillis();
            postInvalidateOnAnimation();
        }

        void showShot(android.graphics.Bitmap picture, String project) {
            pic = picture;
            shotBy = project;
            shotAt = SystemClock.uptimeMillis();
            postInvalidateOnAnimation();
        }

        void add(List<Event> evs) {
            long now = SystemClock.uptimeMillis();
            for (Event e : evs) {
                long at = now + e.at;
                if (e.kind == TOUCH) spots.add(new Spot(at, e.hold, e.move, e.x1, e.y1, e.x2, e.y2));
                else if (e.kind == LABEL) labels.add(new Label(at, e.text));
                else pending.add(new Pending(at, e));
            }
            postInvalidateOnAnimation();
        }

        @Override protected void onDraw(Canvas c) {
            long now = SystemClock.uptimeMillis();
            getLocationOnScreen(loc);             // `input` uses screen coordinates
            c.translate(-loc[0], -loc[1]);

            for (Iterator<Pending> it = pending.iterator(); it.hasNext(); ) {
                Pending p = it.next();
                if (p.at > now) continue;
                it.remove();
                Event e = p.e;
                if (e.kind == DOWN) {
                    if (live != null) live.end = p.at;
                    live = new Spot(p.at, 0, 0, e.x1, e.y1, e.x1, e.y1);
                    live.motion = live.live = true;
                    live.lx = e.x1; live.ly = e.y1;
                    spots.add(live);
                } else if (live != null) {
                    live.lx = e.x1; live.ly = e.y1;
                    if (e.kind == UP) { live.live = false; live.end = p.at; live = null; }
                }
            }

            boolean busy = !pending.isEmpty();
            for (Iterator<Spot> it = spots.iterator(); it.hasNext(); ) {
                Spot s = it.next();
                if (s.live && now - s.start > LIVE_MAX_MS) { s.live = false; s.end = now; if (s == live) live = null; }
                if (s.start > now) { busy = true; continue; }
                if (!s.live && now > s.end + LINGER_MS + FADE_MS) { it.remove(); continue; }
                busy = true;
                float x, y;
                if (s.motion) {
                    x = s.lx;
                    y = s.ly;
                } else {
                    long t = Math.min(now, s.end) - s.start - s.hold;
                    float k = s.move <= 0 ? (t >= 0 ? 1 : 0) : Math.max(0, Math.min(1, t / (float) s.move));
                    x = s.x1 + (s.x2 - s.x1) * k;
                    y = s.y1 + (s.y2 - s.y1) * k;
                }
                float a = s.live || now <= s.end + LINGER_MS ? 1f
                        : 1f - (now - s.end - LINGER_MS) / (float) FADE_MS;
                int fa = fill.getAlpha(), ra = ring.getAlpha();
                fill.setAlpha((int) (fa * a));
                ring.setAlpha((int) (ra * a));
                c.drawCircle(x, y, radius, fill);
                c.drawCircle(x, y, radius, ring);
                fill.setAlpha(fa);
                ring.setAlpha(ra);
            }

            c.translate(loc[0], loc[1]);
            if (flashAt >= 0) {             // the flash: up fast, then down
                long tf = now - flashAt;
                if (tf >= FLASH_MS) flashAt = -1;
                else {
                    busy = true;
                    float a = tf < UP ? tf / (float) UP : 1f - (tf - UP) / (float) (FLASH_MS - UP);
                    white.setColor(Color.argb((int) (255 * a), 255, 255, 255));
                    c.drawRect(0, 0, getWidth(), getHeight(), white);
                }
            }
            if (shotAt >= 0) {
                long t = now - shotAt;
                if (t >= SHOT_MS) { shotAt = -1; pic = null; }
                else {
                    busy = true;
                    float W = getWidth(), H = getHeight();
                    // the screen's outline shrinking into the corner, eased out
                    float k = Math.min(1f, t / (float) SHRINK_MS);
                    k = 1f - (1f - k) * (1f - k) * (1f - k);
                    float tw = W * 0.28f, th = H * 0.28f, m = 24 * dp;
                    float l = m * k, b = H - (140 * dp + 40 * dp) * k;
                    float w = W + (tw - W) * k, h = H + (th - H) * k;
                    float fade = t > SHOT_MS - 400 ? (SHOT_MS - t) / 400f : 1f;
                    frame.setStyle(Paint.Style.STROKE);
                    frame.setStrokeWidth(3 * dp);
                    frame.setColor(Color.argb((int) (255 * fade), 255, 255, 255));
                    frameFill.setColor(Color.argb((int) (90 * fade * k), 200, 200, 200));
                    RectF r = new RectF(l, b - h, l + w, b);
                    float rad = 18 * dp * k;
                    if (pic != null) {          // the screenshot itself, in the shrinking frame
                        picPaint.setAlpha((int) (255 * fade));
                        c.save();
                        android.graphics.Path clip = new android.graphics.Path();
                        clip.addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW);
                        c.clipPath(clip);
                        c.drawBitmap(pic, null, r, picPaint);
                        c.restore();
                    } else c.drawRoundRect(r, rad, rad, frameFill);
                    c.drawRoundRect(r, rad, rad, frame);
                    frame.setStrokeWidth(1 * dp);
                    frame.setColor(Color.argb((int) (160 * fade), 40, 40, 40));
                    c.drawRoundRect(r, rad, rad, frame);
                    if (shotBy != null && k >= 1) {     // under the small picture: who took it, as in the log
                        boolean unknown = CommandLog.UNKNOWN.equals(shotBy);
                        String name = unknown ? "unknown" : shotBy;
                        tagText.setColor(Color.argb((int) (255 * fade), 255, 255, 255));
                        tagText.setTextSize(13 * getResources().getDisplayMetrics().scaledDensity);
                        int col = unknown ? 0xFF7A7F87 : CommandLog.color(shotBy);
                        tagPaint.setColor((col & 0x00FFFFFF) | ((int) (255 * fade) << 24));
                        float tw2 = tagText.measureText(name), ph = 24 * dp, pw = tw2 + 20 * dp;
                        RectF chip2 = new RectF(r.left, r.bottom + 8 * dp, r.left + pw, r.bottom + 8 * dp + ph);
                        c.drawRoundRect(chip2, ph / 2, ph / 2, tagPaint);
                        c.drawText(name, chip2.left + 10 * dp,
                                chip2.centerY() - (tagText.ascent() + tagText.descent()) / 2, tagText);
                    }
                }
            }
            float y = getHeight() - 140 * dp;
            for (Iterator<Label> it = labels.iterator(); it.hasNext(); ) {
                Label l = it.next();
                if (l.start > now) { busy = true; continue; }
                if (now > l.start + LABEL_MS) { it.remove(); continue; }
                busy = true;
                float w = words.measureText(l.text), pad = 12 * dp, h = 32 * dp;
                float left = (getWidth() - w) / 2 - pad;
                c.drawRoundRect(new RectF(left, y - h, left + w + 2 * pad, y), h / 2, h / 2, chip);
                c.drawText(l.text, left + pad, y - h / 2 - (words.ascent() + words.descent()) / 2, words);
                y -= h + 8 * dp;
            }

            if (busy || live != null) postInvalidateOnAnimation();
            else post(TouchOverlay::remove);        // nothing left to show: the layer goes away
        }
    }

    private TouchOverlay() { }
}
