package net.wzmn.adbrelay;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.text.InputType;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Two tabs: "Status" (the line, adb on the phone, protection, a new computer asking) and "Commands" (what ran).
 * Built in code, no layout files; colours come from the system's palette (Material You), light or dark.
 */
public class MainActivity extends Activity {
    private static final int CMD_LINES = 8, CMD_CHARS = 240, DET_LINES = 12;
    private static final int[] IDLE_CHOICES = {15, 30, 60, 120, 240, 0};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); handler.postDelayed(this, 1000); }
    };

    private int cBg, cCard, cText, cText2, cAccent, cOnAccent, cAccentSoft, cOk, cWarn, cBad, cIdle;
    private int dp;

    private Button tabStatus, tabLog, tabSettings;
    private View statusPage, logPage, settingsPage;
    /** Settings: what is set once (auto-close, the computer, protection, the setup steps). */
    private LinearLayout settingsCol;
    private TextView tapsDetail;
    private Button tapsButton;
    private boolean showingLog;
    private View protOffCard, guardCard;

    private View dot;
    private TextView lineTitle, lineDetail;
    private Button linePrimary, lineToggle;
    private TextView adbTitle, adbDetail;
    private Button adbButton;
    private Spinner idleSpinner;
    private View askCard, certCard;
    private TextView certDetail, pcCert;
    private TextView askDetail;
    private Button askApprove;
    private TextView guardTitle, guardDetail;
    private Button guardButton, askCheck;
    private View batteryCard;
    /** Cards for daily use, hidden until the setup is finished. */
    private final List<View> dailyCards = new java.util.ArrayList<>();
    private View setupCard;
    private Step[] steps;
    /** The owner opened the setup steps from the main screen. */
    private boolean setupShown;
    private Button setupClose;
    private TextView setupHostHint, wifiStepState, trustStepDetail, appStepDetail, pcStepDetail;
    private Button trustStepButton, appStepButton, pcStepApprove, pcStepCheck;
    static final String PREF_SETUP_DONE = "setup_done";
    private volatile boolean guardBusy, askBusy;

    private android.widget.ListView logListView;
    private LogAdapter logAdapter;
    private LinearLayout filterRow;
    private TextView logEmpty;
    private int shownLogVersion = -1;
    /** null = all projects; CommandLog.UNKNOWN = unknown; else a project name. */
    private String filterProject;
    private boolean filterRoot, filterShots;
    private String shownFilterKey = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        CommandLog.init(this);
        RelayService.loadComputer(this);
        dp = (int) getResources().getDisplayMetrics().density;
        palette();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(cBg);

        LinearLayout header = column(16, 16, 16, 8);
        header.addView(text("Remote adb", 26, cText, true));
        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(0, 12 * dp, 0, 0);
        tabStatus = baseButton("Status");
        tabLog = baseButton("Commands");
        tabs.addView(tabStatus, new LinearLayout.LayoutParams(0, 44 * dp, 1));
        tabs.addView(new View(this), new LinearLayout.LayoutParams(8 * dp, 1));
        tabs.addView(tabLog, new LinearLayout.LayoutParams(0, 44 * dp, 1));
        tabSettings = baseButton("Settings");
        tabs.addView(new View(this), new LinearLayout.LayoutParams(8 * dp, 1));
        tabs.addView(tabSettings, new LinearLayout.LayoutParams(0, 44 * dp, 1));
        header.addView(tabs);
        root.addView(header);
        tabStatus.setOnClickListener(v -> showTab(0));
        tabLog.setOnClickListener(v -> showTab(1));
        tabSettings.setOnClickListener(v -> showTab(2));

        statusPage = buildStatusPage();
        logPage = buildLogPage();
        root.addView(statusPage, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(logPage, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(settingsPage, new LinearLayout.LayoutParams(-1, 0, 1));

        // Android 15 draws edge to edge: keep clear of the status and navigation bars.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
            // The keyboard too: the page then shrinks above it, and the scroll keeps the field being typed in visible.
            android.graphics.Insets ime = insets.getInsets(android.view.WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
            return insets;
        });
        setContentView(root);
        showTab("log".equals(getIntent().getStringExtra("tab")) ? 1 : 0);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if ("log".equals(i.getStringExtra("tab"))) showTab(1);
    }

    @Override protected void onResume() {
        super.onResume();
        Root.forget();
        shownLogVersion = -1;
        handler.post(tick);
        // Opening the app looks whether our adb key still works (at most once a minute), so the screen is current.
        Context app = getApplicationContext();
        if (Root.available() && Guard.isApproved(app) && System.currentTimeMillis() - lastKeyLook > 60_000) {
            lastKeyLook = System.currentTimeMillis();
            new Thread(() -> Guard.touch(app), "key").start();
        }
    }
    private static long lastKeyLook;
    @Override protected void onPause() { handler.removeCallbacks(tick); super.onPause(); }

    // ---------------- pages ----------------

    private View buildStatusPage() {
        LinearLayout page = column(16, 8, 16, 24);
        settingsCol = column(16, 8, 16, 24);

        setupCard = buildSetup();
        page.addView(setupCard);

        LinearLayout line = card();
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        dot = new View(this);
        row.addView(dot, new LinearLayout.LayoutParams(14 * dp, 14 * dp));
        lineTitle = text("", 20, cText, true);
        lineTitle.setPaddingRelative(12 * dp, 0, 0, 0);
        row.addView(lineTitle, new LinearLayout.LayoutParams(0, -2, 1));
        line.addView(row);
        lineDetail = text("", 15, cText2, false);
        lineDetail.setPadding(0, 8 * dp, 0, 12 * dp);
        line.addView(lineDetail);
        LinearLayout buttons = new LinearLayout(this);
        linePrimary = filledButton("");
        lineToggle = outlinedButton("");
        buttons.addView(linePrimary, new LinearLayout.LayoutParams(0, -2, 1));
        buttons.addView(new View(this), new LinearLayout.LayoutParams(8 * dp, 1));
        buttons.addView(lineToggle, new LinearLayout.LayoutParams(0, -2, 1));
        line.addView(buttons);
        lineToggle.setOnClickListener(v -> {
            if (RelayService.isEnabled(this)) RelayService.stop(this); else RelayService.start(this);
            refresh();
        });
        page.addView(line);
        dailyCards.add(line);

        LinearLayout ask = card();
        ask.setBackground(rounded(cAccentSoft, 0));
        ask.addView(text("A new computer asks for access", 18, cText, true));
        askDetail = text("", 15, cText, false);
        askDetail.setTextIsSelectable(true);
        askDetail.setPadding(0, 8 * dp, 0, 12 * dp);
        ask.addView(askDetail);
        askApprove = filledButton("Approve this computer");
        askApprove.setOnClickListener(v -> runAsk(true));
        ask.addView(askApprove);
        Button askIgnore = textButton("Ignore it (don't approve)");
        askIgnore.setOnClickListener(v -> { Approver.ignore(getApplicationContext()); refresh(); });
        ask.addView(askIgnore);
        askCard = ask;
        page.addView(ask);
        dailyCards.add(ask);

        LinearLayout cert = card();
        cert.setBackground(rounded(cAccentSoft, 0));
        cert.addView(text("Trust this computer?", 18, cText, true));
        certDetail = text("", 15, cText, false);
        certDetail.setTextIsSelectable(true);
        certDetail.setPadding(0, 8 * dp, 0, 12 * dp);
        cert.addView(certDetail);
        Button trust = filledButton("Trust this certificate");
        trust.setOnClickListener(v -> {
            if (Tls.trustPending(getApplicationContext())) RelayService.connectNow(this);
        });
        cert.addView(trust);
        certCard = cert;
        page.addView(cert);
        dailyCards.add(cert);

        LinearLayout adb = card();
        adbTitle = text("", 18, cText, true);
        adb.addView(adbTitle);
        adbDetail = text("", 15, cText2, false);
        adbDetail.setPadding(0, 8 * dp, 0, 8 * dp);
        adb.addView(adbDetail);
        LinearLayout idle = card();
        idle.addView(text("Close adb automatically", 18, cText, true));
        TextView idleHint = text("When nothing ran for this long, the app closes adb; it opens again from the main screen "
                + "or its notification.", 14, cText2, false);
        idleHint.setPadding(0, 8 * dp, 0, 0);
        idle.addView(idleHint);
        idleSpinner = new Spinner(this);
        String[] labels = new String[IDLE_CHOICES.length];
        int sel = 0, current = RelayService.idleMinutes(this);
        for (int i = 0; i < IDLE_CHOICES.length; i++) {
            int m = IDLE_CHOICES[i];
            labels[i] = m == 0 ? "Never" : m < 60 ? "After " + m + " min unused"
                    : m == 60 ? "After 1 hour unused" : "After " + (m / 60) + " hours unused";
            if (m == current) sel = i;
        }
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        idleSpinner.setAdapter(ad);
        idleSpinner.setSelection(sel);
        idleSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (IDLE_CHOICES[pos] == RelayService.idleMinutes(MainActivity.this)) return;
                RelayService.prefs(MainActivity.this).edit()
                        .putInt(RelayService.PREF_IDLE_MIN, IDLE_CHOICES[pos]).apply();
                RelayService.lastUseAt = System.currentTimeMillis();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        idle.addView(idleSpinner);
        settingsCol.addView(idle);
        adbButton = outlinedButton("");
        adbButton.setOnClickListener(v -> RelayService.adbSwitch(this, !AdbSwitch.isOn(this)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = 8 * dp;
        adb.addView(adbButton, lp);
        page.addView(adb);
        dailyCards.add(adb);

        LinearLayout guard = card();
        guardTitle = text("", 18, cText, true);
        guard.addView(guardTitle);
        guardDetail = text("", 14, cText2, false);
        guardDetail.setTextIsSelectable(true);
        guardDetail.setPadding(0, 8 * dp, 0, 8 * dp);
        guard.addView(guardDetail);
        guardButton = filledButton("Approve this app in adb");
        guardButton.setOnClickListener(v -> {
            if (guardBusy) return;
            guardBusy = true;
            Context app = getApplicationContext();
            new Thread(() -> { Guard.apply(app, true); guardBusy = false; }).start();
        });
        guard.addView(guardButton);
        askCheck = textButton("Check for a new computer asking");
        askCheck.setOnClickListener(v -> runAsk(false));
        guard.addView(askCheck);
        settingsCol.addView(guard);
        guardCard = guard;

        LinearLayout taps = card();
        taps.addView(text("Show the computer's taps", 18, cText, true));
        tapsDetail = text("", 14, cText2, false);
        tapsDetail.setPadding(0, 8 * dp, 0, 8 * dp);
        taps.addView(tapsDetail);
        tapsButton = outlinedButton("");
        tapsButton.setOnClickListener(v -> {
            if (!TouchOverlay.allowed(this)) {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
                RelayService.prefs(this).edit().putBoolean(TouchOverlay.PREF_SHOW, true).apply();
            } else {
                boolean on = !TouchOverlay.wanted(this);
                RelayService.prefs(this).edit().putBoolean(TouchOverlay.PREF_SHOW, on).apply();
                if (!on) TouchOverlay.clear();
            }
            refreshTaps();
        });
        taps.addView(tapsButton);
        settingsCol.addView(taps);

        Extras.AdbOpener rs = Extras.adbOpener(this);
        if (rs != null) {       // the owner's private build only
            LinearLayout root = card();
            root.addView(text(rs.title(), 18, cText, true));
            rootDetail = text(rs.status(), 14, cText2, false);
            rootDetail.setPadding(0, 8 * dp, 0, 0);
            root.addView(rootDetail);
            settingsCol.addView(root);
        }

        LinearLayout off = card();
        off.addView(text("Protection is off", 18, cBad, true));
        TextView offT = text("Other apps on the phone could reach adb while it's open. Settings has the details.",
                15, cText2, false);
        offT.setPadding(0, 8 * dp, 0, 12 * dp);
        off.addView(offT);
        Button toSettings = outlinedButton("Open settings");
        toSettings.setOnClickListener(v -> { showTab(2); point(guardCard); });
        off.addView(toSettings);
        protOffCard = off;
        page.addView(off);
        dailyCards.add(off);

        LinearLayout pc = card();
        pc.addView(text("Computer", 18, cText, true));
        // Shown: the address in use, with a quiet "Change". Editing opens the fields with Save and Cancel.
        TextView pcNow = text("", 16, cText, false);
        pcNow.setTextDirection(View.TEXT_DIRECTION_LTR);
        pcNow.setTextIsSelectable(true);
        pcNow.setPadding(0, 8 * dp, 0, 0);
        pc.addView(pcNow);
        Button change = textButton("Change the address");
        pc.addView(change);
        LinearLayout edit = new LinearLayout(this);
        edit.setOrientation(LinearLayout.VERTICAL);
        edit.setVisibility(View.GONE);
        TextView pcHint = text("The computer's address as the phone reaches it, and the relay's port. "
                + "A wrong address can't connect the phone to a stranger: the app talks only to the computer whose "
                + "certificate you trusted.", 14, cText2, false);
        pcHint.setPadding(0, 8 * dp, 0, 8 * dp);
        edit.addView(pcHint);
        LinearLayout addr = new LinearLayout(this);
        addr.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        EditText host = new EditText(this);
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        host.setTextColor(cText);
        host.setTextDirection(View.TEXT_DIRECTION_LTR);
        host.setImeHintLocales(new android.os.LocaleList(Locale.US));
        EditText port = new EditText(this);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        port.setTextColor(cText);
        addr.addView(host, new LinearLayout.LayoutParams(0, -2, 3));
        addr.addView(text(":", 18, cText2, false));
        addr.addView(port, new LinearLayout.LayoutParams(0, -2, 1));
        edit.addView(addr);
        LinearLayout eb = new LinearLayout(this);
        Button save = filledButton("Save");
        Button cancel = outlinedButton("Cancel");
        eb.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
        eb.addView(new View(this), new LinearLayout.LayoutParams(8 * dp, 1));
        eb.addView(cancel, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = 8 * dp;
        edit.addView(eb, slp);
        pc.addView(edit);
        Runnable showNow = () -> {
            pcNow.setText(RelayService.computerHost + ":" + RelayService.computerPort);
            edit.setVisibility(View.GONE);
            pcNow.setVisibility(View.VISIBLE);
            change.setVisibility(View.VISIBLE);
        };
        showNow.run();
        change.setOnClickListener(v -> {
            host.setText(RelayService.computerHost);
            port.setText(String.valueOf(RelayService.computerPort));
            pcNow.setVisibility(View.GONE);
            change.setVisibility(View.GONE);
            edit.setVisibility(View.VISIBLE);
            host.requestFocus();
        });
        cancel.setOnClickListener(v -> showNow.run());
        save.setOnClickListener(v -> {
            String h = host.getText().toString().trim();
            int pt;
            try { pt = Integer.parseInt(port.getText().toString().trim()); } catch (NumberFormatException e) { pt = -1; }
            if (h.isEmpty() || !h.matches("[A-Za-z0-9.:\\-]+") || pt < 1 || pt > 65535) {
                pcHint.setText("That address or port isn't valid.");
                return;
            }
            RelayService.setComputer(this, h, pt);
            showNow.run();
        });
        pcCert = text("", 13, cText2, false);
        pcCert.setTextIsSelectable(true);
        pcCert.setPadding(0, 12 * dp, 0, 0);
        pc.addView(pcCert);
        Button forget = textButton("Forget the trusted certificate");
        forget.setOnClickListener(v -> { Tls.forget(getApplicationContext()); RelayService.connectNow(this); });
        pc.addView(forget);
        settingsCol.addView(pc);

        LinearLayout battery = card();
        battery.addView(text("Battery restricted", 18, cText, true));
        TextView bt = text("While restricted, Android may cut the connection when the phone sleeps.", 15, cText2, false);
        bt.setPadding(0, 8 * dp, 0, 12 * dp);
        battery.addView(bt);
        Button bb = outlinedButton("Remove battery restriction");
        bb.setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))));
        battery.addView(bb);
        batteryCard = battery;
        page.addView(battery);
        dailyCards.add(battery);

        Button again = textButton("Show the setup steps");
        again.setOnClickListener(v -> { setupShown = true; showTab(0); });
        settingsCol.addView(again);

        settingsPage = scroll(settingsCol);
        return scroll(page);
    }

    // ---------------- setup ----------------

    /** One step of the setup: a numbered row, and its instructions, open only while it's the step to do. */
    private final class Step {
        final TextView mark, title;
        final LinearLayout body;
        boolean done;

        Step(LinearLayout parent, int n, String name) {
            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, 10 * dp, 0, 10 * dp);
            mark = text(String.valueOf(n), 14, cText, true);
            mark.setGravity(Gravity.CENTER);
            row.addView(mark, new LinearLayout.LayoutParams(28 * dp, 28 * dp));
            title = text(name, 16, cText, true);
            title.setPaddingRelative(12 * dp, 0, 0, 0);
            row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            parent.addView(row);
            body = new LinearLayout(MainActivity.this);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setPaddingRelative(40 * dp, 0, 0, 12 * dp);
            parent.addView(body);
        }

        TextView say(String s) {
            TextView t = text(s, 15, cText2, false);
            t.setPadding(0, 0, 0, 8 * dp);
            body.addView(t);
            return t;
        }

        /** A command to type on the computer: monospace, selectable. */
        void code(String s) {
            TextView t = text(s, 13, cText, false);
            t.setTypeface(Typeface.MONOSPACE);
            t.setTextDirection(View.TEXT_DIRECTION_LTR);
            t.setTextIsSelectable(true);
            t.setPadding(12 * dp, 8 * dp, 12 * dp, 8 * dp);
            t.setBackground(rounded(cBg, 0));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = 8 * dp;
            body.addView(t, lp);
        }

        Button button(Button b) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = 8 * dp;
            body.addView(b, lp);
            return b;
        }

        /** state: 0 done, 1 the step to do now, 2 later. */
        void show(int state) {
            body.setVisibility(state == 1 ? View.VISIBLE : View.GONE);
            mark.setText(state == 0 ? "✓" : (String) mark.getTag());
            mark.setBackground(state == 0 ? circle(cOk) : state == 1 ? circle(cAccent) : rounded(0, cText2));
            mark.setTextColor(state == 0 ? 0xFFFFFFFF : state == 1 ? cOnAccent : cText2);
            title.setTextColor(state == 2 ? cText2 : cText);
        }
    }

    private View buildSetup() {
        LinearLayout c = card();
        c.addView(text("Setup", 22, cText, true));
        TextView intro = text("Do the steps in order: each one opens when the one before it is done. "
                + "Set up the computer's side first (README, Setup); step 4 connects the two.", 14, cText2, false);
        intro.setPadding(0, 6 * dp, 0, 8 * dp);
        c.addView(intro);
        steps = new Step[7];

        Step s = steps[0] = new Step(c, 1, "Allow notifications");
        s.say("The app shows its state in a notification, and uses one to tell you when a computer asks for access.");
        s.button(filledButton("Allow notifications")).setOnClickListener(v ->
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1));

        s = steps[1] = new Step(c, 2, "Let it run in the background");
        s.say("Otherwise Android may cut the connection while the phone sleeps.");
        s.button(filledButton("Allow")).setOnClickListener(v -> startActivity(new Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))));

        s = steps[2] = new Step(c, 3, "Enter the computer's address");
        setupHostHint = s.say("The computer's address as the phone reaches it (through your VPN when away from home), "
                + "and the relay's port, normally 7000.");
        LinearLayout addr = new LinearLayout(this);
        addr.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        EditText host = new EditText(this);
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        host.setHint("address");
        host.setText(RelayService.computerHost);
        host.setTextColor(cText);
        host.setTextDirection(View.TEXT_DIRECTION_LTR);
        host.setImeHintLocales(new android.os.LocaleList(Locale.US));
        EditText port = new EditText(this);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        port.setText(String.valueOf(RelayService.computerPort));
        port.setTextColor(cText);
        addr.addView(host, new LinearLayout.LayoutParams(0, -2, 3));
        addr.addView(text(":", 18, cText2, false));
        addr.addView(port, new LinearLayout.LayoutParams(0, -2, 1));
        s.body.addView(addr);
        s.button(filledButton("Save")).setOnClickListener(v -> {
            String h = host.getText().toString().trim();
            int pt;
            try { pt = Integer.parseInt(port.getText().toString().trim()); } catch (NumberFormatException e) { pt = -1; }
            if (h.isEmpty() || !h.matches("[A-Za-z0-9.:\\-]+") || pt < 1 || pt > 65535) {
                setupHostHint.setText("That address or port isn't valid.");
                return;
            }
            RelayService.setComputer(this, h, pt);
            if (!RelayService.isEnabled(this)) RelayService.start(this);
            refresh();
        });

        s = steps[3] = new Step(c, 4, "Connect the computer (at home)");
        s.say("adb stays closed until the computer opens it, now and after every phone restart. With the phone on "
                + "the same Wi-Fi as the computer, turn on Developer options › Wireless debugging.");
        s.button(outlinedButton("Open Developer options")).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)));
        wifiStepState = s.say("");
        s.say("Only the first time: tap \"Pair device with pairing code\" and run, with the address, port and code "
                + "it shows:");
        s.code("docker exec adb-relay-adb adb pair <address>:<port> <code>");
        s.say("Then, with the port shown on the Wireless debugging screen itself (not the pairing port):");
        s.code("scripts/after-reboot.sh <port>");
        s.say("The first time, it also approves this app in adb and gives the relay this app's certificate, so the "
                + "relay lets this phone in.");

        s = steps[4] = new Step(c, 5, "Trust the computer");
        trustStepDetail = s.say("");
        trustStepButton = s.button(filledButton("Trust this computer"));
        trustStepButton.setOnClickListener(v -> {
            if (Tls.trustPending(getApplicationContext())) RelayService.connectNow(this);
            refresh();
        });

        s = steps[5] = new Step(c, 6, "Approve this app in adb");
        appStepDetail = s.say("");
        appStepButton = s.button(filledButton("Approve this app in adb"));
        appStepButton.setOnClickListener(v -> {
            if (guardBusy) return;
            guardBusy = true;
            Context app = getApplicationContext();
            new Thread(() -> { Guard.apply(app, true); guardBusy = false; }).start();
        });

        s = steps[6] = new Step(c, 7, "The computer runs its first command");
        pcStepDetail = s.say("");
        pcStepApprove = s.button(filledButton("Approve this computer"));
        pcStepApprove.setOnClickListener(v -> runAsk(true));
        pcStepCheck = s.button(outlinedButton("Check for a computer asking"));
        pcStepCheck.setOnClickListener(v -> runAsk(false));

        for (int i = 0; i < steps.length; i++) steps[i].mark.setTag(String.valueOf(i + 1));
        setupClose = textButton("Everything is set up. Close");
        setupClose.setOnClickListener(v -> { setupShown = false; refresh(); });
        c.addView(setupClose);
        return c;
    }

    /** Updates the setup card; returns true while the setup isn't finished. */
    private boolean refreshSetup() {
        android.content.SharedPreferences p = RelayService.prefs(this);
        if (RelayService.computerUsed && !p.getBoolean(RelayService.PREF_COMPUTER_USED, false))
            p.edit().putBoolean(RelayService.PREF_COMPUTER_USED, true).apply();
        if (p.getBoolean(PREF_SETUP_DONE, false) && !setupShown) return false;
        boolean approved = Guard.isApproved(this);
        boolean trusted = Tls.trustedFingerprint(this) != null;
        boolean hostSet = RelayService.computerHost != null && !RelayService.computerHost.isEmpty();
        boolean connected = p.getBoolean(RelayService.PREF_EVER_CONNECTED, false);

        steps[0].done = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        steps[1].done = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        steps[2].done = hostSet;
        steps[3].done = RelayService.adbUp || approved;
        steps[4].done = trusted;
        steps[5].done = approved || !Root.available();   // without root the app doesn't use its adb key
        steps[6].done = p.getBoolean(RelayService.PREF_COMPUTER_USED, false);

        // Set up before this screen existed (approved, trusted, connected): no need to walk through it again.
        boolean all = approved && trusted && hostSet && connected;
        if (!all) { all = true; for (Step st : steps) all &= st.done; }
        if (all && !p.getBoolean(PREF_SETUP_DONE, false)) p.edit().putBoolean(PREF_SETUP_DONE, true).apply();
        setupClose.setVisibility(all ? View.VISIBLE : View.GONE);
        if (all && !setupShown) return false;

        int current = -1;
        for (int i = 0; i < steps.length; i++) if (!steps[i].done) { current = i; break; }
        for (int i = 0; i < steps.length; i++) {
            // A question the phone is asking right now (trust, a new key) opens its step even out of order.
            boolean asking = (i == 4 && Tls.pendingRelayFp != null) || (i == 6 && Approver.pendingFp != null);
            steps[i].show(steps[i].done ? 0 : (i == current || asking) ? 1 : 2);
        }

        boolean wifiDebug = Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", 0) == 1;
        wifiStepState.setText(wifiDebug
                ? "Wireless debugging: on ✓ Now the computer, below. This step ticks itself once after-reboot.sh has "
                  + "opened adb."
                : "Wireless debugging: off. This step ticks itself once after-reboot.sh has opened adb.");
        wifiStepState.setTextColor(wifiDebug ? cOk : cText2);

        String pfp = Tls.pendingRelayFp;
        if (pfp != null) {
            trustStepDetail.setText("The app reached the computer. Trust it only if this fingerprint matches the one "
                    + "the computer shows (openssl x509 -in relay/tls/relay.crt -noout -fingerprint -sha256):\n" + pfp);
        } else {
            RelayService.State st = RelayService.isEnabled(this) ? RelayService.shownState() : RelayService.State.OFF;
            String t = "Waiting for the app to reach the computer. It then shows the computer's fingerprint here.\nNow: "
                    + shortTitle(st) + ".\nIf after-reboot.sh gave up waiting meanwhile, that's fine: the app connects as soon as "
                    + "you trust the computer.";
            if (!RelayService.lastError.isEmpty()) t += "\n" + RelayService.lastError;
            trustStepDetail.setText(t);
        }
        trustStepButton.setVisibility(pfp != null ? View.VISIBLE : View.GONE);

        String a = "So the app can guard adb after a restart. after-reboot.sh approves it (step 4), and this step "
                + "ticks itself within half a minute.\nOnly if it doesn't: plug the phone into a USB cable (without one "
                + "the phone closes its \"Allow debugging?\" question at once), tap the button, check that the fingerprint "
                + "in the question matches this one, tick \"Always allow\", and allow:\n" + AdbClient.fingerprint();
        if (guardBusy) a += "\n\nWaiting for your answer on the phone…";
        else if (!Guard.status.isEmpty()) a += "\n\n" + Guard.status;
        appStepDetail.setText(a);
        appStepButton.setEnabled(!guardBusy);

        String fp = Approver.pendingFp;
        String d;
        if (fp != null) {
            d = "A computer asks for adb access. Approve it only if this fingerprint matches the one in "
                    + "docker logs adb-relay-adb | grep fingerprint\n" + fp;
            if (askBusy) d += "\n\nApproving…";
        } else {
            d = "This ticks itself when a command from the computer goes through, for example the check at the end of "
                    + "after-reboot.sh, or:\n docker exec adb-relay-adb phone test shell echo ok\nIf the computer's adb "
                    + "key isn't trusted yet (it was paired in step 4, so usually it is), it shows up here to approve.";
            if (askBusy) d += "\n\nChecking…";
            else if (!Approver.status.isEmpty()) d += "\n\n" + Approver.status;
        }
        pcStepDetail.setText(d);
        pcStepApprove.setVisibility(fp != null ? View.VISIBLE : View.GONE);
        pcStepApprove.setEnabled(!askBusy);
        pcStepCheck.setVisibility(fp == null && approved ? View.VISIBLE : View.GONE);
        pcStepCheck.setEnabled(!askBusy);
        return true;
    }

    private View buildLogPage() {
        LinearLayout page = column(16, 8, 16, 0);
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(text("What ran on the phone", 18, cText, true), new LinearLayout.LayoutParams(0, -2, 1));
        Button clear = textButton("Clear");
        clear.setOnClickListener(v -> CommandLog.clear());
        head.addView(clear);
        page.addView(head);
        TextView hint = text("A project that runs `phone <project> ...` on the computer shows up by name.",
                13, cText2, false);
        hint.setPadding(0, 0, 0, 8 * dp);
        page.addView(hint);
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        filterRow = new LinearLayout(this);
        filterRow.setPadding(0, 0, 0, 8 * dp);
        hs.addView(filterRow);
        page.addView(hs);
        logEmpty = text("Nothing here.", 15, cText2, false);
        logEmpty.setPadding(0, 24 * dp, 0, 0);
        logEmpty.setGravity(Gravity.CENTER_HORIZONTAL);
        page.addView(logEmpty);
        logListView = new android.widget.ListView(this);
        logListView.setDivider(null);
        logListView.setSelector(new android.graphics.drawable.ColorDrawable(0));
        logListView.setClipToPadding(false);
        logListView.setPadding(0, 0, 0, 24 * dp);
        logAdapter = new LogAdapter();
        logListView.setAdapter(logAdapter);
        page.addView(logListView, new LinearLayout.LayoutParams(-1, 0, 1));
        return page;
    }

    /** One row per entry; rows are recycled, so a long log costs no more than a screenful of views. */
    private final class LogAdapter extends android.widget.BaseAdapter {
        List<CommandLog.Entry> items = new java.util.ArrayList<>();
        final SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
        final SimpleDateFormat date = new SimpleDateFormat("dd/MM HH:mm", Locale.ROOT);

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        final class Holder { TextView chip, root, when, cmd, det, more; android.widget.ImageView shot; }
        /** Small screenshot copies already read from disk, by file name. */
        final android.util.LruCache<String, android.graphics.Bitmap> shots = new android.util.LruCache<>(12);
        /** Entries opened in full (by a tap), keyed by time and text. */
        final java.util.Set<String> expanded = new java.util.HashSet<>();

        @Override public View getView(int i, View v, android.view.ViewGroup parent) {
            Holder h;
            if (v == null) {
                LinearLayout c = card();
                c.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, -2));
                c.setPadding(14 * dp, 12 * dp, 14 * dp, 12 * dp);
                LinearLayout wrap = new LinearLayout(MainActivity.this);
                wrap.setOrientation(LinearLayout.VERTICAL);
                wrap.setPadding(0, 0, 0, 10 * dp);
                h = new Holder();
                LinearLayout top = new LinearLayout(MainActivity.this);
                top.setGravity(Gravity.CENTER_VERTICAL);
                h.chip = text("", 12, 0xFFFFFFFF, true);
                h.chip.setPadding(10 * dp, 3 * dp, 10 * dp, 3 * dp);
                top.addView(h.chip);
                h.root = text("root", 12, 0xFFFFFFFF, true);
                h.root.setPadding(8 * dp, 3 * dp, 8 * dp, 3 * dp);
                h.root.setBackground(rounded(cBad, 0));
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2);
                rl.setMarginStart(6 * dp);
                top.addView(h.root, rl);
                top.addView(new View(MainActivity.this), new LinearLayout.LayoutParams(0, 1, 1));
                h.when = text("", 12, cText2, false);
                top.addView(h.when);
                c.addView(top);
                h.cmd = text("", 14, cText, false);
                h.cmd.setPadding(0, 8 * dp, 0, 0);
                h.cmd.setMaxLines(8);
                h.cmd.setEllipsize(android.text.TextUtils.TruncateAt.END);
                c.addView(h.cmd);
                h.shot = new android.widget.ImageView(MainActivity.this);
                h.shot.setAdjustViewBounds(true);
                h.shot.setScaleType(android.widget.ImageView.ScaleType.FIT_START);
                LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, 260 * dp);
                sl.topMargin = 8 * dp;
                c.addView(h.shot, sl);
                h.det = text("", 12, cText2, false);
                h.det.setTypeface(Typeface.MONOSPACE);
                h.det.setTextDirection(View.TEXT_DIRECTION_LTR);
                h.det.setPadding(0, 6 * dp, 0, 0);
                h.det.setMaxLines(12);
                h.det.setEllipsize(android.text.TextUtils.TruncateAt.END);
                c.addView(h.det);
                h.more = text("", 13, cAccent, true);
                h.more.setPadding(0, 6 * dp, 0, 0);
                c.addView(h.more);
                c.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
                wrap.addView(c);
                wrap.setTag(h);
                v = wrap;
            } else {
                h = (Holder) v.getTag();
            }
            CommandLog.Entry e = items.get(i);
            boolean unknown = CommandLog.UNKNOWN.equals(e.project);
            boolean app = CommandLog.APP.equals(e.project);
            h.chip.setText(unknown ? "unknown" : e.project);
            h.chip.setTextColor(app ? cOnAccent : 0xFFFFFFFF);
            h.chip.setBackground(rounded(unknown ? cIdle : app ? cAccent : projectColor(e.project), 0));
            h.root.setVisibility(e.isRoot() ? View.VISIBLE : View.GONE);
            h.when.setText((DateUtils.isToday(e.time) ? time : date).format(new Date(e.time)));
            String key = e.time + "|" + e.text;
            boolean full = expanded.contains(key);
            // Cut long commands short, and say so: the end of a command (a reboot, say) must not hide unseen.
            String shown = e.text.replaceAll("\\s+$", "");   // commands come with a newline at the end
            int lines = shown.split("\n", -1).length, chars = shown.length();
            int detLines = 0;
            for (String d : e.details) detLines += d.split("\n", -1).length;
            boolean longOne = lines > CMD_LINES || chars > CMD_CHARS || detLines > DET_LINES;
            h.cmd.setText(shown);
            h.cmd.setMaxLines(full ? Integer.MAX_VALUE : CMD_LINES);
            h.det.setMaxLines(full ? Integer.MAX_VALUE : DET_LINES);
            if (longOne) {
                h.more.setText(full ? "Show less" : lines > CMD_LINES
                        ? "… " + (lines - CMD_LINES) + " more lines. Tap to show all"
                        : "… Tap to show all");
                h.more.setVisibility(View.VISIBLE);
                v.setOnClickListener(x -> {
                    if (!expanded.remove(key)) expanded.add(key);
                    notifyDataSetChanged();
                });
            } else {
                h.more.setVisibility(View.GONE);
                v.setOnClickListener(null);
                v.setClickable(false);
            }
            h.cmd.setTypeface(app ? Typeface.DEFAULT : Typeface.MONOSPACE);
            h.cmd.setTextDirection(app ? View.TEXT_DIRECTION_FIRST_STRONG : View.TEXT_DIRECTION_LTR);
            java.io.File sf = CommandLog.shotFile(e);
            android.graphics.Bitmap bm = null;
            if (sf != null) {
                bm = shots.get(e.shot);
                if (bm == null && sf.exists()) {
                    bm = android.graphics.BitmapFactory.decodeFile(sf.getPath());
                    if (bm != null) shots.put(e.shot, bm);
                }
            }
            h.shot.setImageBitmap(bm);
            h.shot.setVisibility(bm != null ? View.VISIBLE : View.GONE);
            h.shot.setOnClickListener(bm == null ? null : x -> showShot(sf, e));
            if (e.details.isEmpty()) {
                h.det.setVisibility(View.GONE);
            } else {
                StringBuilder dd = new StringBuilder();
                for (String d : e.details) { if (dd.length() > 0) dd.append('\n'); dd.append("↳ ").append(d); }
                h.det.setText(dd);
                h.det.setVisibility(View.VISIBLE);
            }
            return v;
        }
    }

    /** Scrolls the Settings page to a card and lights it up for a moment, so it's clear where a button led. */
    private void point(View card) {
        ScrollView sv = (ScrollView) settingsPage;
        sv.post(() -> {
            sv.smoothScrollTo(0, Math.max(0, card.getTop() - 16 * dp));
            card.setBackground(rounded(cAccentSoft, cAccent));
            handler.postDelayed(() -> card.setBackground(rounded(cCard, 0)), 1800);
        });
    }

    private void showTab(int t) {
        showingLog = t == 1;
        statusPage.setVisibility(t == 0 ? View.VISIBLE : View.GONE);
        logPage.setVisibility(t == 1 ? View.VISIBLE : View.GONE);
        settingsPage.setVisibility(t == 2 ? View.VISIBLE : View.GONE);
        styleTab(tabStatus, t == 0);
        styleTab(tabLog, t == 1);
        styleTab(tabSettings, t == 2);
        if (t == 2) refreshRoot();
        shownLogVersion = -1;
        refresh();
    }

    // ---------------- refresh ----------------

    private void refresh() {
        if (showingLog) refreshLog(); else refreshStatus();
        refreshTaps();
    }

    private TextView rootDetail;

    private void refreshRoot() {
        Extras.AdbOpener rs = Extras.adbOpener(this);
        if (rs == null || rootDetail == null) return;
        rs.refresh(() -> rootDetail.setText(rs.status()));
        rootDetail.setText(rs.status());
    }

    private void refreshTaps() {
        boolean allowed = TouchOverlay.allowed(this), on = allowed && TouchOverlay.wanted(this);
        tapsDetail.setText(!allowed
                ? "Grey circles on the screen where the computer taps and swipes, and a short note for the keys it "
                  + "presses, and a flash when it takes a screenshot, like Android's \"Show taps\" (which shows only fingers). Needs \"Display over other apps\"."
                : on ? "On: grey circles show where the computer taps and swipes, a short note for keys and typing, and "
                       + "a flash when it takes a screenshot (after it, so the flash isn't in the picture)."
                       + " Nothing stays on the screen in between, or after the computer disconnects."
                     : "Off.");
        tapsButton.setText(!allowed ? "Allow \"Display over other apps\"" : on ? "Turn off" : "Turn on");
    }

    private void refreshStatus() {
        boolean setup = refreshSetup();
        setupCard.setVisibility(setup ? View.VISIBLE : View.GONE);
        for (int i : new int[]{0, 3}) dailyCards.get(i).setVisibility(View.VISIBLE);   // the line, adb
        boolean enabled = RelayService.isEnabled(this);
        RelayService.State s = enabled ? RelayService.shownState() : RelayService.State.OFF;
        int color;
        switch (s) {
            case ACTIVE: case OPEN: color = cOk; break;
            case DIALING: case WAITING: case NO_NETWORK: color = cWarn; break;
            case ADB_CLOSED: case NO_COMPUTER: color = cIdle; break;
            case CERT_PENDING: color = cWarn; break;
            default: color = cBad;
        }
        dot.setBackground(circle(color));
        lineTitle.setText(shortTitle(s));
        String d = RelayService.text(s);
        if (s == RelayService.State.WAITING) {
            long secs = Math.max(0, (RelayService.nextTryAt - System.currentTimeMillis()) / 1000);
            d += "\nNext try in " + secs + " s.";
        }
        if ((s == RelayService.State.WAITING || s == RelayService.State.DIALING) && !RelayService.lastError.isEmpty())
            d += "\n" + RelayService.lastError;
        if (Root.available() && Guard.keyLost(this))
            d += "\n\nThis app's own adb key is no longer approved: Android removed it (it does when a computer is "
                    + "paired over Wireless debugging). Until it is approved again the app can't turn protection on "
                    + "after a reboot or approve a new computer. To fix it, on the computer (from anywhere): scripts/app-key.sh.";
        if (Approver.pendingFp != null)
            d += "\n\nA new computer asks for adb access, and can't run commands until you approve it (below).";
        lineDetail.setText(d);
        lineToggle.setText(enabled ? "Turn the app off" : "Turn on");

        boolean adbOn = AdbSwitch.isOn(this), can = AdbSwitch.canControl(this);
        if (s == RelayService.State.WAITING || s == RelayService.State.NO_NETWORK) {
            linePrimary.setText("Connect now");
            linePrimary.setOnClickListener(v -> RelayService.connectNow(this));
            linePrimary.setEnabled(true);
            linePrimary.setVisibility(View.VISIBLE);
        } else if (s == RelayService.State.ADB_CLOSED && can) {
            // Switched on but not listening yet (takes a second or two): say so, rather than ask again.
            boolean opening = adbOn && System.currentTimeMillis() < RelayService.adbOpeningUntil;
            linePrimary.setText(opening ? "Opening adb…" : "Open adb");
            linePrimary.setOnClickListener(v -> RelayService.adbSwitch(this, true));
            linePrimary.setEnabled(!opening);
            linePrimary.setVisibility(View.VISIBLE);
        } else {
            linePrimary.setVisibility(View.GONE);
            linePrimary.setEnabled(true);
        }

        adbTitle.setText(adbOn ? "adb on the phone: open" : "adb on the phone: closed");
        StringBuilder ad = new StringBuilder();
        int min = RelayService.idleMinutes(this);
        if (adbOn && min > 0 && s.ordinal() >= RelayService.State.WAITING.ordinal()) {
            long left = (RelayService.lastUseAt + min * 60_000L - System.currentTimeMillis()) / 60_000;
            ad.append("Closes in ").append(Math.max(0, left)).append(" min if unused.");
        } else if (!adbOn) {
            ad.append("After a phone restart the computer has to open it once. After that it can be opened and closed here.");
        } else {
            ad.append("Doesn't close by itself.");
        }
        String last = RelayService.prefs(this).getString("last_switch", "");
        if (!last.isEmpty()) ad.append("\nLast: ").append(last);
        if (!can) ad.append("\nThe app can't switch adb yet; after-reboot.sh gives it the permission.");
        if (!Root.available()) ad.append("\nNo protection on this phone (no root): see Settings.");
        adbDetail.setText(ad);
        adbButton.setText(adbOn ? "Close adb now" : "Open adb");
        adbButton.setEnabled(can);

        String fp = Approver.pendingFp;
        askCard.setVisibility(fp != null ? View.VISIBLE : View.GONE);
        if (fp != null) {
            String t = "Approve only if the fingerprint matches what the computer shows:\n" + fp + "\nThe computer's previous key will be removed.";
            if (askBusy) t += "\n\nApproving…";
            askDetail.setText(t);
            askApprove.setEnabled(!askBusy);
        }

        boolean approved = Guard.isApproved(this);
        boolean root = Root.available();
        boolean on = root && (Guard.rulesOk || Guard.doneThisBoot(this));
        // Nothing listens on adb's port (after a reboot it stays closed until the computer opens it): then there is
        // nothing to guard yet, and no reason for alarm.
        boolean exposed = root && !on && RelayService.adbUp;
        guardTitle.setText(on ? "Protection: on" : !root ? "Protection: not available (no root)"
                : exposed ? "Protection: off" : "Protection: turns on when adb opens");
        protOffCard.setVisibility(exposed ? View.VISIBLE : View.GONE);
        StringBuilder gd = new StringBuilder();
        if (!root) gd.append("Guarding adb needs root (su from adb's shell), which this phone doesn't have. So while adb "
                + "is open, it listens on every network the phone is on, not only inside the phone, and any app on "
                + "the phone can reach it. What still keeps them out is adb's key approval: only a computer whose key "
                + "you approved gets in. Keep adb closed when you don't use it, and the auto-close time short.\n"
                + "A new computer's key is approved by the phone's own \"Allow debugging?\" question (on some phones "
                + "only with a USB cable plugged in), or by pairing it in Wireless debugging.");
        else if (on) gd.append("Only this app can connect to adb on the phone, and only from inside the phone.");
        else if (!approved) gd.append("The app needs adb approval once (USB cable or pairing) to turn protection on after every restart.");
        else gd.append("Turns on when adb opens.");
        if (root) {
            gd.append("\nThis app's key fingerprint: ").append(AdbClient.fingerprint());
            if (guardBusy) gd.append("\nConnecting to adb…");
            else if (!Guard.status.isEmpty()) gd.append("\n").append(Guard.status);
        }
        if (root && fp == null) {
            if (askBusy) gd.append("\nChecking…");
            else if (!Approver.status.isEmpty()) gd.append("\n").append(Approver.status);
        }
        guardDetail.setText(gd);
        guardButton.setVisibility(root && !approved && !on ? View.VISIBLE : View.GONE);
        guardButton.setEnabled(!guardBusy);
        askCheck.setVisibility(root ? View.VISIBLE : View.GONE);
        askCheck.setEnabled(!askBusy);

        String pfp = Tls.pendingRelayFp;
        certCard.setVisibility(pfp != null ? View.VISIBLE : View.GONE);
        if (pfp != null) {
            certDetail.setText((Tls.pendingIsChange
                    ? "The computer presented a DIFFERENT certificate than the trusted one. Trust it only if you "
                      + "replaced the computer's key yourself.\n\n"
                    : "First contact with this computer. ")
                    + "Trust it only if this SHA-256 fingerprint matches the computer's "
                    + "(openssl x509 -in relay/tls/relay.crt -noout -fingerprint -sha256):\n" + pfp);
        }
        String tfp = Tls.trustedFingerprint(this);
        pcCert.setText(tfp == null ? "No certificate trusted yet: the first connection will ask."
                : "Trusted certificate (SHA-256):\n" + tfp);

        boolean exempt = getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        batteryCard.setVisibility(exempt ? View.GONE : View.VISIBLE);
        // During the setup the main screen shows only its steps (Settings stays up to date).
        if (setup) for (View v : dailyCards) v.setVisibility(View.GONE);
    }

    private static String shortTitle(RelayService.State s) {
        switch (s) {
            case ACTIVE: return "In use: the computer is running commands";
            case OPEN: return "Connected to the computer";
            case DIALING: return "Connecting…";
            case WAITING: return "Waiting to retry";
            case NO_NETWORK: return "No network";
            case ADB_CLOSED: return "adb closed";
            case NO_COMPUTER: return "No computer set";
            case CERT_PENDING: return "Confirm the computer";
            default: return "Off";
        }
    }

    private void refreshLog() {
        String key = filterProject + "|" + filterRoot + "|" + filterShots;
        if (CommandLog.version == shownLogVersion && key.equals(shownFilterKey)) return;
        shownLogVersion = CommandLog.version;
        shownFilterKey = key;
        List<CommandLog.Entry> all = CommandLog.snapshot();

        // filter chips: All, root, then every project seen (unknown last)
        java.util.LinkedHashSet<String> projects = new java.util.LinkedHashSet<>();
        boolean anyUnknown = false;
        for (CommandLog.Entry e : all) {
            if (CommandLog.UNKNOWN.equals(e.project)) anyUnknown = true; else projects.add(e.project);
        }
        filterRow.removeAllViews();
        addFilterChip("All", filterProject == null, v -> { filterProject = null; refreshLog(); });
        addFilterChip("root only", filterRoot, v -> { filterRoot = !filterRoot; refreshLog(); });
        addFilterChip("screenshots", filterShots, v -> { filterShots = !filterShots; refreshLog(); });
        for (String p : projects) {
            addFilterChip(p, p.equals(filterProject), v -> { filterProject = p; refreshLog(); });
        }
        if (anyUnknown) addFilterChip("unknown", CommandLog.UNKNOWN.equals(filterProject),
                v -> { filterProject = CommandLog.UNKNOWN; refreshLog(); });

        List<CommandLog.Entry> shown = new java.util.ArrayList<>();
        for (CommandLog.Entry e : all) {
            if (filterProject != null && !filterProject.equals(e.project)) continue;
            if (filterRoot && !e.isRoot()) continue;
            if (filterShots && !e.text.startsWith(CommandLog.SHOT_TEXT)) continue;
            shown.add(e);
        }
        logAdapter.items = shown;
        logAdapter.notifyDataSetChanged();
        logEmpty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        logEmpty.setText(all.isEmpty() ? "Nothing has run yet." : "Nothing matches this filter.");
    }

    private void addFilterChip(String label, boolean on, View.OnClickListener click) {
        TextView c = text(label, 13, on ? cText : cText2, on);
        c.setPadding(14 * dp, 6 * dp, 14 * dp, 6 * dp);
        c.setBackground(on ? rounded(cAccentSoft, 0) : rounded(0x00000000, (cText2 & 0x00FFFFFF) | 0x55000000));
        c.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginEnd(8 * dp);
        filterRow.addView(c, lp);
    }

    // ---------------- actions ----------------

    private void runAsk(boolean approve) {
        if (askBusy) return;
        askBusy = true;
        Context app = getApplicationContext();
        new Thread(() -> {
            if (approve) {
                if (Approver.approve(app)) {
                    app.startService(new Intent(app, RelayService.class).setAction(RelayService.ACTION_REDIAL));
                }
            } else if (!Approver.check(app)) {
                if (Approver.status.isEmpty()) Approver.status = "No new computer is asking for access.";
            }
            askBusy = false;
        }).start();
    }

    // ---------------- look ----------------

    private void palette() {
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        cBg = getColor(night ? android.R.color.system_neutral1_900 : android.R.color.system_neutral1_10);
        cCard = getColor(night ? android.R.color.system_neutral1_800 : android.R.color.system_neutral1_50);
        cText = getColor(night ? android.R.color.system_neutral1_50 : android.R.color.system_neutral1_900);
        cText2 = getColor(night ? android.R.color.system_neutral2_200 : android.R.color.system_neutral2_700);
        cAccent = getColor(night ? android.R.color.system_accent1_200 : android.R.color.system_accent1_600);
        cOnAccent = getColor(night ? android.R.color.system_accent1_900 : android.R.color.system_accent1_0);
        cAccentSoft = getColor(night ? android.R.color.system_accent1_700 : android.R.color.system_accent1_100);
        cOk = night ? 0xFF66BB6A : 0xFF2E7D32;
        cWarn = night ? 0xFFFFB74D : 0xFFE08600;
        cBad = night ? 0xFFEF5350 : 0xFFC62828;
        cIdle = night ? 0xFF8A8F98 : 0xFF7A7F87;
    }

    private int projectColor(String p) { return CommandLog.color(p); }

    /** A screenshot from the Commands tab, over the whole screen; a tap closes it. */
    private void showShot(java.io.File f, CommandLog.Entry e) {
        android.graphics.Bitmap bm = android.graphics.BitmapFactory.decodeFile(f.getPath());
        if (bm == null) return;
        android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setBackgroundColor(0xFF000000);
        col.setPadding(12 * dp, 12 * dp, 12 * dp, 12 * dp);
        TextView cap = text((CommandLog.UNKNOWN.equals(e.project) ? "unknown" : e.project) + " · "
                + (DateUtils.isToday(e.time) ? new java.text.SimpleDateFormat("HH:mm:ss")
                : new java.text.SimpleDateFormat("dd/MM HH:mm:ss")).format(new Date(e.time)), 14, 0xFFFFFFFF, true);
        cap.setGravity(Gravity.CENTER);
        cap.setPadding(0, 0, 0, 10 * dp);
        col.addView(cap);
        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setImageBitmap(bm);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        col.addView(iv, new LinearLayout.LayoutParams(-1, 0, 1));
        col.setOnClickListener(x -> d.dismiss());
        iv.setOnClickListener(x -> d.dismiss());
        d.setContentView(col);
        d.show();
    }

    private LinearLayout column(int l, int t, int r, int b) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(l * dp, t * dp, r * dp, b * dp);
        return v;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(18 * dp, 16 * dp, 18 * dp, 16 * dp);
        c.setBackground(rounded(cCard, 0));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = 12 * dp;
        c.setLayoutParams(lp);
        return c;
    }

    private ScrollView scroll(View content) {
        ScrollView s = new ScrollView(this);
        s.addView(content);
        return s;
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setLineSpacing(2 * dp, 1f);
        return t;
    }

    private GradientDrawable rounded(int fill, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(20 * dp);
        if (stroke != 0) g.setStroke(dp + dp / 2, stroke);
        return g;
    }

    private GradientDrawable circle(int fill) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(fill);
        return g;
    }

    private Button baseButton(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setStateListAnimator(null);
        b.setMinHeight(48 * dp);
        b.setPadding(16 * dp, 0, 16 * dp, 0);
        return b;
    }

    private Button filledButton(String s) {
        Button b = baseButton(s);
        b.setBackground(rounded(cAccent, 0));
        b.setTextColor(cOnAccent);
        return b;
    }

    private Button outlinedButton(String s) {
        Button b = baseButton(s);
        b.setBackground(rounded(0x00000000, cAccent));
        b.setTextColor(cAccent);
        return b;
    }

    private Button textButton(String s) {
        Button b = baseButton(s);
        b.setBackgroundColor(0x00000000);
        b.setTextColor(cAccent);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setPadding(0, 0, 0, 0);
        return b;
    }

    private void styleTab(Button b, boolean selected) {
        b.setBackground(selected ? rounded(cAccentSoft, 0) : rounded(0x00000000, (cText2 & 0x00FFFFFF) | 0x55000000));
        b.setTextColor(selected ? cText : cText2);
    }
}
