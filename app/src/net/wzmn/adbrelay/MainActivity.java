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
    private static final int[] IDLE_CHOICES = {15, 30, 60, 120, 240, 0};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); handler.postDelayed(this, 1000); }
    };

    private int cBg, cCard, cText, cText2, cAccent, cOnAccent, cAccentSoft, cOk, cWarn, cBad, cIdle;
    private int dp;

    private Button tabStatus, tabLog;
    private View statusPage, logPage;
    private boolean showingLog;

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
    private volatile boolean guardBusy, askBusy;

    private android.widget.ListView logListView;
    private LogAdapter logAdapter;
    private LinearLayout filterRow;
    private TextView logEmpty;
    private int shownLogVersion = -1;
    /** null = all projects; CommandLog.UNKNOWN = unknown; else a project name. */
    private String filterProject;
    private boolean filterRoot;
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
        header.addView(tabs);
        root.addView(header);
        tabStatus.setOnClickListener(v -> showTab(false));
        tabLog.setOnClickListener(v -> showTab(true));

        statusPage = buildStatusPage();
        logPage = buildLogPage();
        root.addView(statusPage, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(logPage, new LinearLayout.LayoutParams(-1, 0, 1));

        // Android 15 draws edge to edge: keep clear of the status and navigation bars.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        setContentView(root);
        showTab("log".equals(getIntent().getStringExtra("tab")));

        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if ("log".equals(i.getStringExtra("tab"))) showTab(true);
    }

    @Override protected void onResume() { super.onResume(); shownLogVersion = -1; handler.post(tick); }
    @Override protected void onPause() { handler.removeCallbacks(tick); super.onPause(); }

    // ---------------- pages ----------------

    private View buildStatusPage() {
        LinearLayout page = column(16, 8, 16, 24);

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
        askCard = ask;
        page.addView(ask);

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

        LinearLayout adb = card();
        adbTitle = text("", 18, cText, true);
        adb.addView(adbTitle);
        adbDetail = text("", 15, cText2, false);
        adbDetail.setPadding(0, 8 * dp, 0, 8 * dp);
        adb.addView(adbDetail);
        adb.addView(text("Close automatically:", 15, cText, false));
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
        adb.addView(idleSpinner);
        adbButton = outlinedButton("");
        adbButton.setOnClickListener(v -> RelayService.adbSwitch(this, !AdbSwitch.isOn(this)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = 8 * dp;
        adb.addView(adbButton, lp);
        page.addView(adb);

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
        page.addView(guard);

        LinearLayout pc = card();
        pc.addView(text("Computer", 18, cText, true));
        TextView pcHint = text("Where the app calls. It connects only to the computer holding the certificate built into the app, "
                + "so a wrong address can't connect it to a stranger.", 14, cText2, false);
        pcHint.setPadding(0, 8 * dp, 0, 8 * dp);
        pc.addView(pcHint);
        LinearLayout addr = new LinearLayout(this);
        addr.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        EditText host = new EditText(this);
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        host.setText(RelayService.computerHost);
        host.setTextColor(cText);
        host.setTextDirection(View.TEXT_DIRECTION_LTR);
        EditText port = new EditText(this);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        port.setText(String.valueOf(RelayService.computerPort));
        port.setTextColor(cText);
        addr.addView(host, new LinearLayout.LayoutParams(0, -2, 3));
        addr.addView(text(":", 18, cText2, false));
        addr.addView(port, new LinearLayout.LayoutParams(0, -2, 1));
        pc.addView(addr);
        Button save = outlinedButton("Save and connect");
        save.setOnClickListener(v -> {
            String h = host.getText().toString().trim();
            int pt;
            try { pt = Integer.parseInt(port.getText().toString().trim()); } catch (NumberFormatException e) { pt = -1; }
            if (h.isEmpty() || !h.matches("[A-Za-z0-9.:\\-]+") || pt < 1 || pt > 65535) {
                pcHint.setText("Invalid address or port.");
                return;
            }
            RelayService.setComputer(this, h, pt);
            pcHint.setText("Saved. Calling " + h + ":" + pt + ".");
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = 8 * dp;
        pc.addView(save, slp);
        pcCert = text("", 13, cText2, false);
        pcCert.setTextIsSelectable(true);
        pcCert.setPadding(0, 12 * dp, 0, 0);
        pc.addView(pcCert);
        Button forget = textButton("Forget the trusted certificate");
        forget.setOnClickListener(v -> { Tls.forget(getApplicationContext()); RelayService.connectNow(this); });
        pc.addView(forget);
        page.addView(pc);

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

        return scroll(page);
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

        final class Holder { TextView chip, root, when, cmd, det; }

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
                h.det = text("", 12, cText2, false);
                h.det.setTypeface(Typeface.MONOSPACE);
                h.det.setTextDirection(View.TEXT_DIRECTION_LTR);
                h.det.setPadding(0, 6 * dp, 0, 0);
                h.det.setMaxLines(12);
                h.det.setEllipsize(android.text.TextUtils.TruncateAt.END);
                c.addView(h.det);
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
            h.cmd.setText(e.text);
            h.cmd.setTypeface(app ? Typeface.DEFAULT : Typeface.MONOSPACE);
            h.cmd.setTextDirection(app ? View.TEXT_DIRECTION_FIRST_STRONG : View.TEXT_DIRECTION_LTR);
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

    private void showTab(boolean log) {
        showingLog = log;
        statusPage.setVisibility(log ? View.GONE : View.VISIBLE);
        logPage.setVisibility(log ? View.VISIBLE : View.GONE);
        styleTab(tabStatus, !log);
        styleTab(tabLog, log);
        shownLogVersion = -1;
        refresh();
    }

    // ---------------- refresh ----------------

    private void refresh() {
        if (showingLog) refreshLog(); else refreshStatus();
    }

    private void refreshStatus() {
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
        lineDetail.setText(d);
        lineToggle.setText(enabled ? "Turn the app off" : "Turn on");

        boolean adbOn = AdbSwitch.isOn(this), can = AdbSwitch.canControl(this);
        if (s == RelayService.State.WAITING || s == RelayService.State.NO_NETWORK) {
            linePrimary.setText("Connect now");
            linePrimary.setOnClickListener(v -> RelayService.connectNow(this));
            linePrimary.setVisibility(View.VISIBLE);
        } else if (s == RelayService.State.ADB_CLOSED && can) {
            linePrimary.setText("Open adb");
            linePrimary.setOnClickListener(v -> RelayService.adbSwitch(this, true));
            linePrimary.setVisibility(View.VISIBLE);
        } else {
            linePrimary.setVisibility(View.GONE);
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
        if (!can) ad.append("\nThe app can't switch adb yet; it gets the permission by itself on its next adb connection.");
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
        boolean on = Guard.rulesOk || Guard.doneThisBoot(this);
        guardTitle.setText(on ? "Protection: on" : "Protection: off");
        StringBuilder gd = new StringBuilder();
        if (on) gd.append("Only this app can connect to adb on the phone, and only from inside the phone.");
        else if (!approved) gd.append("The app needs adb approval once (USB cable or pairing) to turn protection on after every restart.");
        else gd.append("Turns on when adb opens.");
        gd.append("\nThis app's key fingerprint: ").append(AdbClient.fingerprint());
        if (guardBusy) gd.append("\nConnecting to adb…");
        else if (!Guard.status.isEmpty()) gd.append("\n").append(Guard.status);
        if (fp == null) {
            if (askBusy) gd.append("\nChecking…");
            else if (!Approver.status.isEmpty()) gd.append("\n").append(Approver.status);
        }
        guardDetail.setText(gd);
        guardButton.setVisibility(!approved && !on ? View.VISIBLE : View.GONE);
        guardButton.setEnabled(!guardBusy);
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
        String key = filterProject + "|" + filterRoot;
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
        for (String p : projects) {
            addFilterChip(p, p.equals(filterProject), v -> { filterProject = p; refreshLog(); });
        }
        if (anyUnknown) addFilterChip("unknown", CommandLog.UNKNOWN.equals(filterProject),
                v -> { filterProject = CommandLog.UNKNOWN; refreshLog(); });

        List<CommandLog.Entry> shown = new java.util.ArrayList<>();
        for (CommandLog.Entry e : all) {
            if (filterProject != null && !filterProject.equals(e.project)) continue;
            if (filterRoot && !e.isRoot()) continue;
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

    private int projectColor(String p) {
        int[] hues = {0xFF1565C0, 0xFF6A1B9A, 0xFF00838F, 0xFFAD1457, 0xFF4E342E, 0xFF2E7D32, 0xFFEF6C00, 0xFF283593};
        return hues[(p.hashCode() & 0x7fffffff) % hues.length];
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
