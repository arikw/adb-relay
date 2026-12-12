package net.wzmn.adbrelay;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * What ran on the phone through adb, newest first, kept across restarts (last MAX entries).
 * An entry is one request: from a project (announced with the computer's `phone <project> ...` wrapper) or
 * unknown, with the raw adb services that followed it as details.
 */
final class CommandLog {
    static final int MAX = 300;
    /** adb services that arrive this soon after a project's announcement belong to it. */
    static final long ATTACH_MS = 15_000;
    static final String UNKNOWN = "";
    /** Things this app itself did (switching adb, approving a key, guarding the port). */
    static final String APP = "this app";

    static final int MAX_DETAILS = 40;
    private static final java.util.regex.Pattern SU =
            java.util.regex.Pattern.compile("(^|[\\s;&|(`'\"])su(\\s|$)");

    static final class Entry {
        long time;
        String project;   // UNKNOWN if not announced
        String text;
        final List<String> details = new ArrayList<>();
        /** Still taking the services that carry out this announcement (not saved: only matters for seconds). */
        boolean open;
        /** A screenshot: the file name of a small copy of what was on the screen (in shotsDir), or null. */
        String shot;

        /** Ran as root: the command or one of its parts goes through `su`. */
        boolean isRoot() {
            if (SU.matcher(text).find()) return true;
            for (String d : details) if (SU.matcher(d).find()) return true;
            return false;
        }
    }

    private static final List<Entry> entries = new ArrayList<>();   // newest first
    private static boolean loaded;
    private static File file;
    /** Small copies of the screenshots the computer took, one per screenshot entry; deleted with the entry. */
    private static File shotsDir;
    static final String SHOT_TEXT = "Screenshot taken";
    /** Told when someone starts working on the phone (see started()). */
    interface Listener { void started(String project, String text); }
    static volatile Listener listener;
    /** Quiet this long, and the next command counts as the start of new work. */
    static final long QUIET_MS = 10 * 60_000;
    private static long lastActivityAt;
    private static String lastAlertProject;

    /**
     * Alerts once per stretch of work: at the first command after QUIET_MS of silence, or when another
     * project joins in. Not for every command, and not for this app's own actions.
     */
    private static void maybeAlert(String project, String text, long previousActivity) {
        long now = System.currentTimeMillis();
        if (now - previousActivity > QUIET_MS || !project.equals(lastAlertProject)) {
            lastAlertProject = project;
            Listener l = listener;
            if (l != null) l.started(project, text);
        }
    }

    /** Changes on every update, so the screen knows when to redraw. */
    static volatile int version;

    static synchronized void init(Context c) {
        if (loaded) return;
        loaded = true;
        file = new File(c.createDeviceProtectedStorageContext().getFilesDir(), "commands.log");
        shotsDir = new File(file.getParentFile(), "shots");
        try {
            if (!file.exists()) return;
            Entry cur = null;
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                if (line.startsWith("E\t")) {
                    String[] f = line.split("\t", 4);
                    if (f.length < 4) continue;
                    cur = new Entry();
                    cur.time = Long.parseLong(f[1]);
                    cur.project = unescape(f[2]);
                    cur.text = unescape(f[3]);
                    entries.add(0, cur);
                } else if (line.startsWith("D\t") && cur != null) {
                    cur.details.add(unescape(line.substring(2)));
                } else if (line.startsWith("S\t") && cur != null) {
                    cur.shot = line.substring(2);
                }
            }
            while (entries.size() > MAX) entries.remove(entries.size() - 1);
            // pictures no entry points to any more (the log was cut while they were being written, say)
            java.util.Set<String> kept = new java.util.HashSet<>();
            for (Entry e : entries) if (e.shot != null) kept.add(e.shot);
            File[] all = shotsDir.listFiles();
            if (all != null) for (File f : all) if (!kept.contains(f.getName())) f.delete();
        } catch (Exception ignored) { }
        version++;
    }

    static synchronized List<Entry> snapshot() {
        return new ArrayList<>(entries);
    }

    /** Which project the newest entry belongs to (right after a command was logged: the one that ran it). */
    static synchronized String newestProject() {
        return entries.isEmpty() ? UNKNOWN : entries.get(0).project;
    }

    /** A project's color, the same everywhere it is shown (the log's chips, the screenshot note). */
    static int color(String p) {
        int[] hues = {0xFF1565C0, 0xFF6A1B9A, 0xFF00838F, 0xFFAD1457, 0xFF4E342E, 0xFF2E7D32, 0xFFEF6C00, 0xFF283593};
        return hues[(p.hashCode() & 0x7fffffff) % hues.length];
    }

    /**
     * The computer took a screenshot: an entry for the project that took it, with a small copy of what was on the
     * screen (pic null: the picture didn't pass through here, e.g. saved to a file and never pulled). Kept like
     * the rest of the log, on the phone only, and deleted with its entry. Off the main thread (writes a file).
     */
    static void screenshot(String project, android.graphics.Bitmap pic) {
        String name = null;
        if (pic != null && shotsDir != null) {
            name = System.currentTimeMillis() + ".jpg";
            try {
                shotsDir.mkdirs();
                int w = Math.min(540, pic.getWidth());     // big enough to look at, opened in full
                android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(pic, w,
                        Math.max(1, pic.getHeight() * w / pic.getWidth()), true);
                try (FileOutputStream out = new FileOutputStream(new File(shotsDir, name))) {
                    small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out);
                }
            } catch (Exception e) {
                name = null;
            }
        }
        synchronized (CommandLog.class) {
            Entry e = new Entry();
            e.time = System.currentTimeMillis();
            e.project = project == null ? UNKNOWN : project;
            e.text = pic != null ? SHOT_TEXT : SHOT_TEXT + " (the picture didn't pass through the app)";
            e.shot = name;
            entries.add(0, e);
            trimAndSave();
        }
    }

    static File shotFile(Entry e) {
        return e.shot == null || shotsDir == null ? null : new File(shotsDir, e.shot);
    }

    private static void dropShot(Entry e) {
        File f = shotFile(e);
        if (f != null) f.delete();
    }

    /** A project announced what it is about to run. */
    static synchronized void announce(String project, String text) {
        Entry e = new Entry();
        e.time = System.currentTimeMillis();
        e.project = project;
        e.text = text;
        e.open = !APP.equals(project);
        entries.add(0, e);
        if (!APP.equals(project)) {
            long prev = lastActivityAt;
            lastActivityAt = e.time;
            maybeAlert(project, text, prev);
        }
        trimAndSave();
    }

    /**
     * A raw adb service ran. If a project announced it a moment ago, it belongs there: an announced shell
     * command takes exactly the one shell service that matches it; anything else announced (install, push,
     * pull) takes what follows for a few seconds. Everything else is logged as unknown.
     */
    static synchronized void service(String text) {
        long now = System.currentTimeMillis();
        Entry last = entries.isEmpty() ? null : entries.get(0);
        long prev = lastActivityAt;
        lastActivityAt = now;   // any command keeps the current stretch of work going
        if (last != null && last.open && now - last.time < ATTACH_MS) {
            boolean shellAnnounced = last.text.startsWith("shell");
            if (shellAnnounced) {
                String said = norm(last.text), ran = norm(text);
                // The computer announces at most 500 characters of a command: a longer one matches by its start.
                boolean cut = last.text.length() >= 480 && ran.startsWith(said);
                if (ran.equals(said) || cut) {
                    if (cut) last.text = "shell " + text.replaceFirst("^shell:\\s*", "");   // the whole command
                    last.open = false;          // matched: the header already shows it
                    version++;
                    return;
                }
            } else {
                if (last.details.size() < MAX_DETAILS) last.details.add(text);
                else if (last.details.size() == MAX_DETAILS) last.details.add("… (more not shown)");
                trimAndSave();
                return;
            }
        }
        Entry e = new Entry();
        e.time = now;
        e.project = UNKNOWN;
        e.text = text;
        entries.add(0, e);
        maybeAlert(UNKNOWN, text, prev);
        trimAndSave();
    }

    /** "shell: a 'b'" and "shell a b" compare equal. */
    private static String norm(String t) {
        String s = t.trim();
        if (s.startsWith("shell:")) s = s.substring(6);
        else if (s.startsWith("shell")) s = s.substring(5);
        return s.replace("'", "").replace("\"", "").trim().replaceAll("\\s+", " ");
    }

    static synchronized void clear() {
        for (Entry e : entries) dropShot(e);
        entries.clear();
        trimAndSave();
    }

    private static final java.util.concurrent.ScheduledExecutorService saver =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
    private static boolean saveQueued;

    /**
     * Trims and marks a change. Writing to disk happens later on its own thread, at most every 2 s, so a
     * burst of commands never slows the relay (which calls this from its copying thread).
     */
    private static void trimAndSave() {
        while (entries.size() > MAX) dropShot(entries.remove(entries.size() - 1));
        version++;
        if (file == null || saveQueued) return;
        saveQueued = true;
        saver.schedule(CommandLog::writeNow, 2, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static void writeNow() {
        String text;
        synchronized (CommandLog.class) {
            saveQueued = false;
            StringBuilder sb = new StringBuilder();
            for (int i = entries.size() - 1; i >= 0; i--) {
                Entry e = entries.get(i);
                sb.append("E\t").append(e.time).append('\t').append(escape(e.project)).append('\t')
                  .append(escape(e.text)).append('\n');
                for (String d : e.details) sb.append("D\t").append(escape(d)).append('\n');
                if (e.shot != null) sb.append("S\t").append(e.shot).append('\n');
            }
            text = sb.toString();
        }
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (Exception ignored) {
            return;
        }
        tmp.renameTo(file);
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t");
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                sb.append(n == 'n' ? '\n' : n == 't' ? '\t' : n);
            } else sb.append(ch);
        }
        return sb.toString();
    }
}
