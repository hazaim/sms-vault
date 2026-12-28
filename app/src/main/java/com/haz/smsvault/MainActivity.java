package com.haz.smsvault;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.provider.Telephony;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.Scope;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SMS Vault: backs up SMS to a Gmail label, or to a local (optionally
 * encrypted) file, and restores from a backup file.
 *
 * Privacy design:
 *  - No server, no analytics, no ads, no trackers.
 *  - Gmail access uses Google OAuth with least-privilege scopes
 *    (gmail.insert + gmail.labels): the app cannot read, send, or delete mail.
 *  - The OAuth access token is kept in memory only.
 *  - SMS content goes only to the user's own Gmail mailbox / chosen file.
 */
public class MainActivity extends Activity {
    private static final int RC_SMS_PERMISSION = 1001;
    private static final int RC_AUTH = 1002;
    private static final int RC_EXPORT = 1003;
    private static final int RC_RESTORE_FILE = 1004;
    private static final int RC_SMS_ROLE = 1005;

    // 60-30-10 palettes, chosen in Settings ("palette" pref):
    //  blue   = Off-White #F8F9FA / Royal Blue #1A73E8 / Warm Amber #F59E0B
    //  maroon = Warm Ivory #FFF8F0 / Maroon #800020 / Antique Gold #C9A227
    private int BLUE = 0xFF1A73E8;
    private int DARK_BLUE = 0xFF1557B0;
    private int ACCENT = 0xFFF59E0B;
    private int ON_PRIMARY = Color.WHITE; // text on BLUE; dark in maroon dark mode
    private int NAV_BG = Color.WHITE;
    private int HEADER_SUB = 0xFFD3E3FD;
    private int TAB_PILL = 0xFFFEF3C7;
    private int GREEN = 0xFF067647; // AA contrast on white; brightened in dark mode
    // Palette switches with system dark mode (set in onCreate).
    private int TEXT = 0xFF111827;
    private int MUTED = 0xFF5B6472;
    private int BG = 0xFFF8F9FA;
    private int CARD_BG = Color.WHITE;
    private int CARD_STROKE = 0xFFE5E7EB;
    private int INPUT_BG = Color.WHITE;
    private int INPUT_STROKE = 0xFFCBD5E1;
    private int SECONDARY_BG = 0xFFE8F0FE;
    private int SECONDARY_STROKE = 0xFFC7D8F8;
    private boolean nightMode = false;
    private float fontScale = 1f;
    private static final int RC_FOLDER = 1006;
    private static final int RC_LOCK = 1007;
    private static final int RC_CALL_LOG = 1008;
    private EditText searchInput;

    private SharedPreferences prefs;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private volatile boolean busy = false;
    private volatile String accessToken; // memory only, never persisted

    private enum PendingAction { NONE, CONNECT, LOAD_LABELS, BACKUP }
    private PendingAction pendingAction = PendingAction.NONE;

    private TextView smsStatus, gmailStatus, lastBackupStatus, statusLog;
    private EditText labelInput, passphraseInput;
    private EditText emailInput;
    private EditText appPasswordInput;
    private EditText hostInput, portInput;
    private TextView providerHelp;
    private LinearLayout providerRow;
    private MailProvider selectedProvider = MailProvider.ALL[0];
    private CredentialStore credentialStore;
    private RadioButton modeSearchable, modeFile;
    private CheckBox incrementalCheck, encryptCheck;
    private Button backupButton, cancelButton;
    private ProgressBar progressBar;

    private File pendingExportFile;
    private volatile boolean lastBackupCompleted = false;
    private List<SmsMessage> pendingRestoreMessages;

    // ---------------- UI construction ----------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("sms_vault", MODE_PRIVATE);
        String theme = prefs.getString("theme", "system");
        boolean systemNight = (getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        nightMode = "dark".equals(theme) || "amoled".equals(theme)
                || ("system".equals(theme) && systemNight);
        fontScale = prefs.getBoolean("largeText", false) ? 1.3f : 1f;
        boolean maroon = "maroon".equals(prefs.getString("palette", "maroon"));
        if (maroon) {
            BLUE = nightMode ? 0xFFE8A0B4 : 0xFF800020;
            DARK_BLUE = 0xFF5C0017;
            ACCENT = 0xFFC9A227;
            BG = nightMode ? 0xFF17100E : 0xFFFFF8F0;
            CARD_BG = nightMode ? 0xFF241A17 : Color.WHITE;
            CARD_STROKE = nightMode ? 0xFF3D2A24 : 0xFFF0E2D6;
            SECONDARY_BG = nightMode ? 0xFF3D1420 : 0xFFF9E8EC;
            SECONDARY_STROKE = nightMode ? 0xFF5C2434 : 0xFFE8C4CE;
            INPUT_BG = nightMode ? 0xFF1A120E : Color.WHITE;
            ON_PRIMARY = nightMode ? 0xFF2A0010 : Color.WHITE;
            NAV_BG = nightMode ? 0xFF241A17 : Color.WHITE;
            HEADER_SUB = 0xFFF3D9C8;
            TAB_PILL = nightMode ? 0xFF3D1420 : 0xFFF6E7C8;
        }
        if (nightMode && !maroon) {
            TEXT = 0xFFF8F9FA;
            MUTED = 0xFFB6C2D2;
            BG = 0xFF0F172A;
            CARD_BG = 0xFF1E293B;
            CARD_STROKE = 0xFF334155;
            INPUT_BG = 0xFF111827;
            INPUT_STROKE = 0xFF3B4A61;
            SECONDARY_BG = 0xFF1E3A5F;
            SECONDARY_STROKE = 0xFF33507E;
            NAV_BG = 0xFF1E293B;
            TAB_PILL = 0xFF453008;
            GREEN = 0xFF34D399;
            if ("amoled".equals(theme)) {
                BG = Color.BLACK; CARD_BG = 0xFF0A0A0A; INPUT_BG = Color.BLACK;
            }
        }
        if (nightMode && maroon) {
            TEXT = 0xFFFFF3E6; MUTED = 0xFFD8C3B8; GREEN = 0xFF6EE7A8;
            if ("amoled".equals(theme)) { BG = Color.BLACK; CARD_BG = 0xFF120A08; INPUT_BG = Color.BLACK; }
        }
        if (prefs.getBoolean("highContrast", false)) {
            TEXT = nightMode ? Color.WHITE : Color.BLACK;
            MUTED = nightMode ? 0xFFE5E7EB : 0xFF1F2937;
            CARD_STROKE = nightMode ? 0xFF9CA3AF : 0xFF374151;
            INPUT_STROKE = nightMode ? 0xFFD1D5DB : 0xFF111827;
        }
        credentialStore = new CredentialStore(this);
        buildUi();
        refreshStatuses();
        maybeLock();
    }

    private boolean lockShown = false;
    private void maybeLock() {
        if (lockShown || !prefs.getBoolean("appLock", false)) return;
        android.app.KeyguardManager km = getSystemService(android.app.KeyguardManager.class);
        if (km != null && km.isDeviceSecure()) {
            lockShown = true;
            Intent intent = km.createConfirmDeviceCredentialIntent(
                    "Unlock SMS Vault", "Confirm it's you to open SMS Vault");
            if (intent != null) startActivityForResult(intent, RC_LOCK);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatuses();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private TextView text(String s, int sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sizeSp * fontScale);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(CARD_BG, CARD_STROKE, 20));
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(16), dp(8), dp(16), dp(8));
        c.setLayoutParams(lp);
        TextView t = text(title, 17, TEXT, true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            t.setAccessibilityHeading(true);
        }
        t.setPadding(0, 0, 0, dp(8));
        c.addView(t);
        parent.addView(c);
        return c;
    }

    private Button button(LinearLayout parent, String label, boolean primary, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15 * fontScale);
        b.setTextColor(primary ? ON_PRIMARY : (BLUE));
        b.setBackground(rounded(primary ? BLUE : SECONDARY_BG, primary ? 0 : SECONDARY_STROKE, 12));
        b.setMinHeight(dp(52));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        parent.addView(b);
        return b;
    }

    private EditText input(LinearLayout parent, String hint, String value, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setText(value);
        e.setTextSize(16 * fontScale);
        e.setTextColor(TEXT);
        e.setBackground(rounded(INPUT_BG, INPUT_STROKE, 12));
        e.setHintTextColor(MUTED);
        e.setContentDescription(hint);
        e.setPadding(dp(14), dp(12), dp(14), dp(12));
        if (password) {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(6), 0, dp(6));
        e.setLayoutParams(lp);
        parent.addView(e);
        return e;
    }

    private LinearLayout[] tabPages;
    private TextView[] tabButtons;
    private android.widget.ImageView[] tabIcons;
    private LinearLayout[] tabCells;
    private TextView heroStatus;
    private android.widget.FrameLayout overlayHost;

    private LinearLayout makePage(android.widget.FrameLayout frame, String title) {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(0, 0, 0, dp(28));
        scroll.addView(page);
        frame.addView(scroll);
        if (title != null) {
            TextView heading = text(title, 26, TEXT, true);
            heading.setPadding(dp(20), dp(24), dp(20), dp(4));
            page.addView(heading);
        }
        return page;
    }

    private void showTab(int index) {
        for (int i = 0; i < tabPages.length; i++) {
            ((View) tabPages[i].getParent()).setVisibility(
                    i == index ? View.VISIBLE : View.GONE);
            tabButtons[i].setTextColor(i == index ? BLUE : MUTED);
            tabButtons[i].setTypeface(i == index ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tabCells[i].setBackground(i == index
                    ? rounded(TAB_PILL, 0, 999) : null);
            tabIcons[i].setColorFilter(i == index ? BLUE : MUTED);
            // Smooth pop on the selected icon; settle the others.
            tabIcons[i].animate().cancel();
            tabIcons[i].animate()
                    .scaleX(i == index ? 1.18f : 1f)
                    .scaleY(i == index ? 1.18f : 1f)
                    .alpha(i == index ? 1f : 0.65f)
                    .setDuration(220)
                    .setInterpolator(new android.view.animation.OvershootInterpolator(2f))
                    .start();
        }
    }

    private void buildUi() {
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(BG);
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        frame.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        shell.addView(frame);
        LinearLayout root = makePage(frame, null);          // Home
        LinearLayout messagesPage = makePage(frame, "Messages");
        LinearLayout restorePage = makePage(frame, "Bring messages back");
        LinearLayout settingsPage = makePage(frame, "Settings");
        tabPages = new LinearLayout[]{root, messagesPage, restorePage, settingsPage};
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(NAV_BG);
        nav.setPadding(dp(8), dp(6), dp(8), dp(10));
        // Edge-to-edge: keep the nav bar above the gesture/navigation bar.
        nav.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(dp(8), dp(6), dp(8),
                    insets.getSystemWindowInsetBottom() + dp(10));
            return insets;
        });
        nav.setMinimumHeight(dp(72));
        nav.setElevation(dp(8));
        String[] labels = {"Home", "Messages", "Restore", "Settings"};
        int[] icons = {R.drawable.ic_home, R.drawable.ic_mail,
                R.drawable.ic_restore, R.drawable.ic_settings};
        tabButtons = new TextView[labels.length];
        tabIcons = new android.widget.ImageView[labels.length];
        tabCells = new LinearLayout[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(android.view.Gravity.CENTER);
            cell.setPadding(dp(4), dp(6), dp(4), dp(6));
            cell.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            android.widget.ImageView icon = new android.widget.ImageView(this);
            icon.setImageResource(icons[i]);
            icon.setLayoutParams(new LinearLayout.LayoutParams(dp(26), dp(26)));
            cell.addView(icon);
            TextView tab = text(labels[i], 13, MUTED, true);
            tab.setGravity(android.view.Gravity.CENTER);
            cell.addView(tab);
            cell.setContentDescription(labels[i] + " tab");
            cell.setOnClickListener(v -> showTab(index));
            tabButtons[i] = tab;
            tabIcons[i] = icon;
            tabCells[i] = cell;
            nav.addView(cell);
        }
        shell.addView(nav);

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(DARK_BLUE);
        header.setPadding(dp(20), dp(28), dp(20), dp(22));
        // Edge-to-edge (targetSdk 35): keep the title clear of the status bar.
        header.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            v.setPadding(dp(20), top + dp(20), dp(20), dp(22));
            return insets;
        });
        header.addView(text("SMS Vault", 28, Color.WHITE, true));
        TextView sub = text("Your messages, safely copied to your own mailbox. "
                + "No server, no ads, no tracking.", 15, HEADER_SUB, false);
        sub.setPadding(0, dp(6), 0, 0);
        header.addView(sub);
        root.addView(header);

        // Hero: are my messages safe?
        LinearLayout hero = card(root, "Are my messages safe?");
        heroStatus = text("", 17, TEXT, true);
        hero.addView(heroStatus);
        Button heroButton = button(hero, "Back up now", true, v -> confirmBackup());
        heroButton.setBackground(rounded(ACCENT, 0, 999));
        heroButton.setTextColor(0xFF1F2937);
        heroButton.setTextSize(18 * fontScale);
        heroButton.setMinHeight(dp(64));
        hero.addView(text("Copied to your own mailbox — never to our servers, "
                + "because there are none.", 13, MUTED, false));

        // Step 1: setup (collapsed once connected — Home stays simple)
        LinearLayout setup = card(root, "Connect your mailbox");
        boolean alreadyConnected = credentialStore.hasCredentials();
        Button setupToggle = button(setup,
                alreadyConnected ? "Mailbox connected ✓ — tap to change" : "Set up mailbox",
                false, v -> { });
        LinearLayout setupBody = new LinearLayout(this);
        setupBody.setOrientation(LinearLayout.VERTICAL);
        setupBody.setVisibility(alreadyConnected ? View.GONE : View.VISIBLE);
        setup.addView(setupBody);
        setupToggle.setOnClickListener(v -> setupBody.setVisibility(
                setupBody.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        smsStatus = text("", 15, TEXT, false);
        setupBody.addView(smsStatus);
        button(setupBody, "Grant SMS permission", false, v -> requestSmsPermission());
        gmailStatus = text("", 15, TEXT, false);
        gmailStatus.setPadding(0, dp(8), 0, 0);
        setupBody.addView(gmailStatus);
        button(setupBody, "Connect Gmail", false, v -> authorize(PendingAction.CONNECT));
        TextView orText = text("Connect with a special key (no technical setup)",
                14, MUTED, true);
        orText.setPadding(0, dp(14), 0, dp(2));
        setupBody.addView(orText);
        setupBody.addView(text("Choose your mailbox:", 14, MUTED, false));
        providerRow = new LinearLayout(this);
        providerRow.setOrientation(LinearLayout.HORIZONTAL);
        providerRow.setPadding(0, dp(6), 0, dp(2));
        setupBody.addView(providerRow);
        buildProviderRow();
        providerHelp = text("", 13, MUTED, false);
        setupBody.addView(providerHelp);
        emailInput = input(setupBody, "Your email address",
                credentialStore.email() == null ? "" : credentialStore.email(), false);
        emailInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        appPasswordInput = input(setupBody, "Special key (app password)", "", true);
        hostInput = input(setupBody, "IMAP server (e.g. imap.example.com)", "", false);
        portInput = input(setupBody, "IMAP port (993)", "993", false);
        portInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        button(setupBody, "Connect mailbox", true, v -> connectWithAppPassword());
        selectProvider(MailProvider.byId(credentialStore.providerId()));
        setupBody.addView(text("Folder in your mailbox for backups:", 14, MUTED, false));
        labelInput = input(setupBody, "e.g. SMS Backup",
                prefs.getString("label", "SMS Backup"), false);
        button(setupBody, "Load my Gmail labels", false, v -> authorize(PendingAction.LOAD_LABELS));
        setupBody.addView(text("Tip: use a nested label like \"Backup/SMS\" if you like. "
                + "A new label is created automatically.", 13, MUTED, false));

        // Step 2: backup
        LinearLayout backup = card(root, "Backup choices");
        Button choicesToggle = button(backup, "Show backup choices", false, v -> { });
        LinearLayout choicesBody = new LinearLayout(this);
        choicesBody.setOrientation(LinearLayout.VERTICAL);
        choicesBody.setVisibility(View.GONE);
        backup.addView(choicesBody);
        choicesToggle.setOnClickListener(v -> {
            boolean show = choicesBody.getVisibility() != View.VISIBLE;
            choicesBody.setVisibility(show ? View.VISIBLE : View.GONE);
            choicesToggle.setText(show ? "Hide backup choices" : "Show backup choices");
        });
        RadioGroup modes = new RadioGroup(this);
        modeSearchable = new RadioButton(this);
        modeSearchable.setText("Readable emails — one per conversation, searchable in your mailbox");
        modeSearchable.setTextSize(15);
        modeSearchable.setTextColor(TEXT);
        modeSearchable.setMinHeight(dp(48));
        modeFile = new RadioButton(this);
        modeFile.setText("Private backup file — fast, one attachment per part, "
                + "can be passphrase-encrypted");
        modeFile.setTextSize(15);
        modeFile.setTextColor(TEXT);
        modeFile.setMinHeight(dp(48));
        modes.addView(modeSearchable);
        modes.addView(modeFile);
        choicesBody.addView(modes);
        boolean fileMode = prefs.getBoolean("fileMode", false);
        (fileMode ? modeFile : modeSearchable).setChecked(true);

        incrementalCheck = new CheckBox(this);
        incrementalCheck.setText("Only new messages since last backup");
        incrementalCheck.setTextSize(15);
        incrementalCheck.setTextColor(TEXT);
        incrementalCheck.setMinHeight(dp(48));
        incrementalCheck.setChecked(prefs.getBoolean("incremental", false));
        choicesBody.addView(incrementalCheck);

        encryptCheck = new CheckBox(this);
        encryptCheck.setText("Encrypt backup file with a passphrase (AES-256)");
        encryptCheck.setTextSize(15);
        encryptCheck.setTextColor(TEXT);
        encryptCheck.setMinHeight(dp(48));
        encryptCheck.setChecked(prefs.getBoolean("encrypt", true));
        choicesBody.addView(encryptCheck);
        passphraseInput = input(choicesBody, "Passphrase (never stored)", "", true);
        choicesBody.addView(text("Encryption applies to backup-file mode and local export. "
                + "If you forget the passphrase, the backup cannot be recovered.", 13, MUTED, false));

        lastBackupStatus = text("", 14, MUTED, false);
        lastBackupStatus.setPadding(0, dp(8), 0, 0);
        backup.addView(lastBackupStatus);

        button(choicesBody, "Preview — count my SMS", false, v -> preview());
        backupButton = button(choicesBody, "Back up now", true, v -> confirmBackup());
        cancelButton = button(backup, "Cancel backup", false, v -> {
            cancelRequested.set(true);
            setStatus("Cancelling after the current email…");
        });
        cancelButton.setVisibility(View.GONE);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setContentDescription("Backup progress");
        progressBar.setVisibility(View.GONE);
        backup.addView(progressBar);
        statusLog = text("", 14, TEXT, false);
        statusLog.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusLog.setPadding(0, dp(8), 0, 0);
        backup.addView(statusLog);

        // Step 3: local file + restore
        LinearLayout local = card(restorePage, "Restore & files");
        local.addView(text("Export works without Gmail — a good first test. "
                + "Restore writes messages back to this phone; Android requires SMS Vault "
                + "to be the temporary default SMS app during restore, then you switch back.",
                14, MUTED, false));
        button(local, "Export backup file", false, v -> exportLocal());
        button(local, "Bring my messages back (restore)", false, v -> pickRestoreFile());
        button(local, "Open default-apps settings (switch SMS app back)", false, v -> {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });

        // Appearance, accessibility, automation
        LinearLayout settings = card(settingsPage, "Appearance & accessibility");
        button(settings, "Theme: " + prefs.getString("theme", "system")
                + " (tap to change)", false, v -> cycleTheme());
        button(settings, "Colours: " + ("maroon".equals(prefs.getString("palette", "maroon"))
                ? "Maroon + Ivory + Gold" : "Royal Blue + Off-White + Amber")
                + " (tap to change)", false, v -> {
            prefs.edit().putString("palette",
                    "maroon".equals(prefs.getString("palette", "maroon")) ? "blue" : "maroon")
                    .apply();
            recreate();
        });
        button(settings, "Replay welcome intro", false, v -> showIntro(0));
        button(settings, "Large text: " + onOff("largeText"), false,
                v -> togglePref("largeText"));
        button(settings, "High contrast: " + onOff("highContrast"), false,
                v -> togglePref("highContrast"));
        button(settings, "App lock (device PIN/fingerprint): " + onOff("appLock"), false,
                v -> togglePref("appLock"));
        button(settings, "Scheduled auto-backup: "
                + prefs.getString("schedule", "off") + " (tap to change)", false,
                v -> cycleSchedule());
        button(settings, "Notify on successful auto-backup: " + onOff("notifySuccess"),
                false, v -> togglePref("notifySuccess"));
        settings.addView(text("Auto-backup uploads only new SMS to your connected "
                + "mailbox and alerts you if it fails. Add the SMS Vault widget to "
                + "your home screen to see the last backup time.", 13, MUTED, false));

        // Search & extra destinations
        LinearLayout extras = card(messagesPage, "Find a message");
        searchInput = input(extras, "Search your SMS (word or number)", "", false);
        button(extras, "Search SMS", false, v -> searchSms());
        button(extras, "Back up to a folder (Drive / NAS / USB / local)", false,
                v -> pickFolder());
        button(extras, "Export readable HTML", false, v -> exportReadable(true));
        button(extras, "Export CSV", false, v -> exportReadable(false));
        button(extras, "Back up call log to mailbox", false, v -> backupCallLog());

        // Security & setup info
        LinearLayout security = card(settingsPage, "Privacy & advanced");
        security.addView(text("Package name:\n" + getPackageName()
                + "\n\nSigning certificate SHA-1 (for your Google Cloud Android OAuth client):\n"
                + signingSha1(), 13, TEXT, false));
        button(security, "Copy SHA-1", false, v -> copyToClipboard("SHA-1", signingSha1()));
        button(security, "Google Cloud setup — step by step", false, v -> showSetupSteps());
        button(security, "Privacy — what this app can and cannot do", false, v -> showPrivacy());
        button(security, "Disconnect Gmail & clear local data", false, v -> disconnect());

        overlayHost = new android.widget.FrameLayout(this);
        overlayHost.addView(shell);
        setContentView(overlayHost);
        showTab(0);
        showSplash();
    }

    private void showSplash() {
        LinearLayout splash = new LinearLayout(this);
        splash.setOrientation(LinearLayout.VERTICAL);
        splash.setGravity(android.view.Gravity.CENTER);
        splash.setBackgroundColor(DARK_BLUE);
        TextView logo = text("✉", 64, ACCENT, true);
        logo.setGravity(android.view.Gravity.CENTER);
        splash.addView(logo);
        TextView name = text("SMS Vault", 36, Color.WHITE, true);
        name.setGravity(android.view.Gravity.CENTER);
        splash.addView(name);
        TextView tag = text("Your messages, safely yours.", 16, 0xFFF3D9A4, false);
        tag.setGravity(android.view.Gravity.CENTER);
        tag.setPadding(0, dp(8), 0, 0);
        splash.addView(tag);
        overlayHost.addView(splash);
        logo.setScaleX(0.6f); logo.setScaleY(0.6f); logo.setAlpha(0f);
        logo.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(500)
                .setInterpolator(new android.view.animation.OvershootInterpolator(1.5f))
                .start();
        splash.postDelayed(() -> splash.animate().alpha(0f).setDuration(350)
                .withEndAction(() -> {
                    overlayHost.removeView(splash);
                    if (!prefs.getBoolean("introSeen", false)) showIntro(0);
                }).start(), 1100);
    }

    private void showIntro(int page) {
        String[][] pages = {
            {"✉", "Welcome to SMS Vault",
             "Your text messages are copied safely to your own mailbox — "
             + "so even if you lose this phone, your messages are not lost."},
            {"🔑", "Connect your mailbox",
             "Pick Gmail, Yahoo or another mailbox and paste a special key "
             + "(we show you where to get it). Never your real password, "
             + "and you can cancel the key any time."},
            {"☁", "Back up with one tap",
             "Tap Back up now on Home. Each conversation becomes a readable "
             + "email you can search in your mailbox. Or set daily auto-backup "
             + "in Settings and forget about it."},
            {"↺", "Bring messages back",
             "New phone? Install SMS Vault, connect the same mailbox, and use "
             + "Restore to bring your messages back. That's it — you're protected."},
        };
        LinearLayout intro = new LinearLayout(this);
        intro.setOrientation(LinearLayout.VERTICAL);
        intro.setGravity(android.view.Gravity.CENTER);
        intro.setBackgroundColor(BG);
        intro.setPadding(dp(32), dp(32), dp(32), dp(32));
        TextView icon = text(pages[page][0], 72, BLUE, true);
        icon.setGravity(android.view.Gravity.CENTER);
        intro.addView(icon);
        TextView title = text(pages[page][1], 28, TEXT, true);
        title.setGravity(android.view.Gravity.CENTER);
        title.setPadding(0, dp(20), 0, dp(12));
        intro.addView(title);
        TextView body = text(pages[page][2], 17, MUTED, false);
        body.setGravity(android.view.Gravity.CENTER);
        intro.addView(body);
        StringBuilder dots = new StringBuilder();
        for (int i = 0; i < pages.length; i++) dots.append(i == page ? "● " : "○ ");
        TextView dotView = text(dots.toString().trim(), 16, ACCENT, true);
        dotView.setGravity(android.view.Gravity.CENTER);
        dotView.setPadding(0, dp(28), 0, dp(8));
        intro.addView(dotView);
        boolean last = page == pages.length - 1;
        Button next = button(intro, last ? "Get started" : "Next", true, v -> {
            overlayHost.removeView(intro);
            if (last) {
                prefs.edit().putBoolean("introSeen", true).apply();
            } else {
                showIntro(page + 1);
            }
        });
        next.setBackground(rounded(ACCENT, 0, 999));
        next.setTextColor(0xFF1F2937);
        next.setMinHeight(dp(60));
        if (!last) {
            button(intro, "Skip", false, v -> {
                overlayHost.removeView(intro);
                prefs.edit().putBoolean("introSeen", true).apply();
            });
        }
        intro.setAlpha(0f);
        intro.setTranslationX(dp(40));
        overlayHost.addView(intro);
        intro.animate().alpha(1f).translationX(0).setDuration(300).start();
    }

    private String onOff(String key) {
        return prefs.getBoolean(key, false) ? "ON" : "OFF";
    }

    private void togglePref(String key) {
        prefs.edit().putBoolean(key, !prefs.getBoolean(key, false)).apply();
        recreate();
    }

    private void cycleTheme() {
        String[] themes = {"system", "light", "dark", "amoled"};
        String current = prefs.getString("theme", "system");
        int next = 0;
        for (int i = 0; i < themes.length; i++) {
            if (themes[i].equals(current)) next = (i + 1) % themes.length;
        }
        prefs.edit().putString("theme", themes[next]).apply();
        recreate();
    }

    private void cycleSchedule() {
        String[] options = {"off", "daily", "weekly"};
        String current = prefs.getString("schedule", "off");
        int next = 0;
        for (int i = 0; i < options.length; i++) {
            if (options[i].equals(current)) next = (i + 1) % options.length;
        }
        String choice = options[next];
        prefs.edit().putString("schedule", choice).apply();
        applySchedule(choice);
        recreate();
    }

    private void applySchedule(String choice) {
        android.app.job.JobScheduler scheduler =
                getSystemService(android.app.job.JobScheduler.class);
        if (scheduler == null) return;
        if ("off".equals(choice)) {
            scheduler.cancel(7001);
            toast("Auto-backup off");
            return;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2001);
        }
        long period = "weekly".equals(choice)
                ? 7L * 24 * 60 * 60 * 1000 : 24L * 60 * 60 * 1000;
        android.app.job.JobInfo job = new android.app.job.JobInfo.Builder(7001,
                new android.content.ComponentName(this, BackupJobService.class))
                .setPeriodic(period)
                .setPersisted(true)
                .setRequiredNetworkType(android.app.job.JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30 * 60 * 1000,
                        android.app.job.JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build();
        scheduler.schedule(job);
        toast("Auto-backup " + choice);
    }

    private void searchSms() {
        String query = searchInput.getText().toString().trim().toLowerCase(Locale.US);
        if (query.isEmpty()) { toast("Type a word or number first"); return; }
        if (!hasSmsPermission()) { requestSmsPermission(); return; }
        setBusy(true);
        executor.execute(() -> {
            List<SmsMessage> all = SmsStore.readAll(this, 0, 0);
            StringBuilder out = new StringBuilder();
            int found = 0;
            for (int i = all.size() - 1; i >= 0 && found < 50; i--) {
                SmsMessage m = all.get(i);
                if (m.body.toLowerCase(Locale.US).contains(query)
                        || m.address.toLowerCase(Locale.US).contains(query)) {
                    found++;
                    out.append(m.address).append(" · ")
                            .append(SmsStore.formatDate(m.date)).append("\n")
                            .append(m.body).append("\n\n");
                }
            }
            int total = found;
            main.post(() -> {
                setBusy(false);
                showDialog(total == 0 ? "No matches" : total + " match(es) (newest first)",
                        total == 0 ? "Nothing found for \"" + query + "\"." : out.toString());
            });
        });
    }

    private void pickFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, RC_FOLDER);
    }

    private void exportReadable(boolean html) {
        if (!hasSmsPermission()) { requestSmsPermission(); return; }
        setBusy(true);
        executor.execute(() -> {
            try {
                List<SmsMessage> all = SmsStore.readAll(this, 0, 0);
                String content = html ? ExportFormats.toHtml(all) : ExportFormats.toCsv(all);
                File file = new File(getCacheDir(), html ? "sms-export.html" : "sms-export.csv");
                try (FileOutputStream fos = new FileOutputStream(file)) {
                    fos.write(content.getBytes(StandardCharsets.UTF_8));
                }
                pendingExportFile = file;
                main.post(() -> {
                    setBusy(false);
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType(html ? "text/html" : "text/csv");
                    intent.putExtra(Intent.EXTRA_TITLE, file.getName());
                    startActivityForResult(intent, RC_EXPORT);
                });
            } catch (Exception e) {
                setBusy(false);
                showDialog("Export failed", String.valueOf(e.getMessage()));
            }
        });
    }

    private void backupCallLog() {
        if (checkSelfPermission(Manifest.permission.READ_CALL_LOG)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_CALL_LOG}, RC_CALL_LOG);
            return;
        }
        if (!gmailConnected()) {
            showDialog("Connect a mailbox first",
                    "Connect Gmail/Yahoo/etc. in step 1, then back up the call log.");
            return;
        }
        setBusy(true);
        setStatus("Reading call log…");
        executor.execute(() -> {
            try {
                StringBuilder body = new StringBuilder("Call log backup\n\n");
                int count = 0;
                try (android.database.Cursor c = getContentResolver().query(
                        android.provider.CallLog.Calls.CONTENT_URI,
                        new String[]{android.provider.CallLog.Calls.NUMBER,
                                android.provider.CallLog.Calls.CACHED_NAME,
                                android.provider.CallLog.Calls.DATE,
                                android.provider.CallLog.Calls.DURATION,
                                android.provider.CallLog.Calls.TYPE},
                        null, null, android.provider.CallLog.Calls.DATE + " DESC")) {
                    while (c != null && c.moveToNext() && count < 5000) {
                        body.append(ExportFormats.callLine(c.getString(0), c.getString(1),
                                c.getLong(2), c.getLong(3), c.getInt(4))).append("\n");
                        count++;
                    }
                }
                MailTransport transport = transport();
                String labelId = transport.ensureLabel(
                        prefs.getString("label", "SMS Backup") + "/Call log");
                byte[] mime = GmailClient.buildTextMessage(
                        "Call log (" + count + " calls)", System.currentTimeMillis(),
                        body.toString(), "Call log");
                transport.insertMessage(mime, labelId, System.currentTimeMillis());
                setBusy(false);
                setStatus("✓ Call log backed up (" + count + " calls).");
            } catch (Exception e) {
                setBusy(false);
                showDialog("Call log backup failed", String.valueOf(e.getMessage()));
            }
        });
    }

    private void folderBackup(Uri treeUri) {
        if (!hasSmsPermission()) { requestSmsPermission(); return; }
        setBusy(true);
        setStatus("Backing up to folder…");
        executor.execute(() -> {
            try {
                getContentResolver().takePersistableUriPermission(treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                List<SmsMessage> all = SmsStore.readAll(this, 0, 0);
                String json = new String(SmsStore.toBackupJson(all, android.os.Build.MODEL),
                        StandardCharsets.UTF_8);
                String name = "sms-vault-" + new SimpleDateFormat("yyyyMMdd-HHmm",
                        Locale.US).format(new Date()) + ".json";
                Uri docId = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                        treeUri, android.provider.DocumentsContract.getTreeDocumentId(treeUri));
                Uri fileUri = android.provider.DocumentsContract.createDocument(
                        getContentResolver(), docId, "application/json", name);
                try (OutputStream out = getContentResolver().openOutputStream(fileUri)) {
                    out.write(json.getBytes(StandardCharsets.UTF_8));
                }
                prefs.edit().putLong("lastBackupAt", System.currentTimeMillis()).apply();
                setBusy(false);
                refreshStatuses();
                setStatus("✓ Folder backup saved: " + name + " (" + all.size() + " SMS).");
            } catch (Exception e) {
                setBusy(false);
                showDialog("Folder backup failed", String.valueOf(e.getMessage()));
            }
        });
    }

    private void refreshStatuses() {
        // May be called from background threads (e.g. after a Gmail error).
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::refreshStatuses);
            return;
        }
        if (smsStatus == null) return;
        boolean granted = hasSmsPermission();
        smsStatus.setText(granted ? "✓ SMS permission granted"
                : "○ SMS permission not granted yet");
        smsStatus.setTextColor(granted ? GREEN : TEXT);
        boolean connected = accessToken != null || credentialStore.hasCredentials();
        gmailStatus.setText(accessToken != null ? "✓ Gmail connected for this session"
                : credentialStore.hasCredentials()
                        ? "✓ Gmail connected (" + credentialStore.email() + ")"
                        : "○ Gmail not connected yet");
        gmailStatus.setTextColor(connected ? GREEN : TEXT);
        long lastAt = prefs.getLong("lastBackupAt", 0);
        String lastError = prefs.getString("lastBackupError", "");
        String health = lastAt > 0
                ? "Last successful backup: " + SmsStore.formatDate(lastAt)
                : "No backup yet on this phone.";
        if (lastAt > 0 && System.currentTimeMillis() - lastAt > 7L * 24 * 3600 * 1000) {
            health += "  ⚠ Over a week old — back up soon.";
        }
        if (!lastError.isEmpty()) health += "\nLast auto-backup error: " + lastError;
        health += "\nNote: RCS/MMS rich chats cannot be read by any third-party app; "
                + "SMS only.";
        lastBackupStatus.setText(health);
        if (heroStatus != null) {
            heroStatus.setText(lastAt > 0
                    ? "✓ You're protected\nLast saved " + SmsStore.formatDate(lastAt)
                    : "○ Not backed up yet\nConnect your mailbox below, then tap Back up now.");
        }
    }

    private void setStatus(String message) {
        main.post(() -> {
            String time = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
            String existing = statusLog.getText().toString();
            String updated = (existing.isEmpty() ? "" : existing + "\n") + time + "  " + message;
            // Keep the log bounded.
            String[] lines = updated.split("\n");
            if (lines.length > 14) {
                updated = String.join("\n", Arrays.copyOfRange(lines, lines.length - 14, lines.length));
            }
            statusLog.setText(updated);
        });
    }

    private void setBusy(boolean value) {
        busy = value;
        main.post(() -> {
            backupButton.setEnabled(!value);
            cancelButton.setVisibility(value ? View.VISIBLE : View.GONE);
            progressBar.setVisibility(value ? View.VISIBLE : View.GONE);
            if (value) {
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } else {
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        });
    }

    private void setProgress(int done, int total) {
        main.post(() -> {
            progressBar.setMax(Math.max(total, 1));
            progressBar.setProgress(done);
        });
    }

    private void toast(String s) {
        main.post(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show());
    }

    private void showDialog(String title, String message) {
        main.post(() -> new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show());
    }

    private void copyToClipboard(String label, String value) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(label, value));
        toast(label + " copied");
    }

    // ---------------- Permissions & Gmail authorization ----------------

    private boolean hasSmsPermission() {
        return checkSelfPermission(Manifest.permission.READ_SMS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestSmsPermission() {
        if (hasSmsPermission()) {
            toast("SMS permission already granted");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("SMS permission")
                .setMessage("SMS Vault needs permission to read your SMS so it can back them up. "
                        + "Messages go only to your own Gmail label or a file you choose. "
                        + "Nothing is sent to any other server.")
                .setPositiveButton("Continue", (d, w) ->
                        requestPermissions(new String[]{Manifest.permission.READ_SMS},
                                RC_SMS_PERMISSION))
                .setNegativeButton("Not now", null)
                .show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == RC_SMS_PERMISSION) {
            refreshStatuses();
            if (hasSmsPermission()) {
                setStatus("SMS permission granted. Tap \"Preview\" to count your messages.");
            } else {
                showDialog("Permission needed",
                        "Without SMS permission the app cannot read messages to back up. "
                                + "You can grant it later in Android Settings → Apps → SMS Vault → Permissions.");
            }
        }
    }

    private void authorize(PendingAction action) {
        if (busy) {
            toast("Please wait for the current task to finish");
            return;
        }
        pendingAction = action;
        if (accessToken != null || credentialStore.hasCredentials()) {
            runPendingAction();
            return;
        }
        AuthorizationRequest request = AuthorizationRequest.builder()
                .setRequestedScopes(Arrays.asList(
                        new Scope(GmailClient.SCOPE_INSERT),
                        new Scope(GmailClient.SCOPE_LABELS)))
                .build();
        Identity.getAuthorizationClient(this).authorize(request)
                .addOnSuccessListener(result -> {
                    if (result.hasResolution()) {
                        try {
                            startIntentSenderForResult(
                                    result.getPendingIntent().getIntentSender(),
                                    RC_AUTH, null, 0, 0, 0);
                        } catch (Exception e) {
                            showDialog("Gmail sign-in", "Could not open Google sign-in: " + e.getMessage());
                        }
                    } else {
                        accessToken = result.getAccessToken();
                        refreshStatuses();
                        runPendingAction();
                    }
                })
                .addOnFailureListener(e -> {
                    String detail = e.getMessage();
                    if (e instanceof ApiException) {
                        detail = "Google sign-in error " + ((ApiException) e).getStatusCode()
                                + ". This usually means the Google Cloud setup is incomplete: "
                                + "Gmail API enabled, OAuth consent screen configured, and an Android "
                                + "OAuth client with this package name + SHA-1 (see \"Security & Google setup\").";
                    }
                    showDialog("Gmail sign-in failed", detail);
                });
    }

    private void runPendingAction() {
        PendingAction action = pendingAction;
        pendingAction = PendingAction.NONE;
        switch (action) {
            case LOAD_LABELS: loadLabels(); break;
            case BACKUP: startBackup(); break;
            case CONNECT:
            default:
                setStatus("Gmail connected. Choose a label, then back up.");
                break;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == RC_LOCK) {
            if (resultCode != RESULT_OK) finish();
            return;
        }
        if (requestCode == RC_FOLDER) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                folderBackup(data.getData());
            }
            return;
        }
        if (requestCode == RC_AUTH) {
            if (resultCode == RESULT_OK && data != null) {
                try {
                    AuthorizationResult result = Identity.getAuthorizationClient(this)
                            .getAuthorizationResultFromIntent(data);
                    accessToken = result.getAccessToken();
                    refreshStatuses();
                    if (accessToken != null) {
                        runPendingAction();
                    } else {
                        showDialog("Gmail sign-in", "Google did not return an access token. Try again.");
                    }
                } catch (ApiException e) {
                    showDialog("Gmail sign-in failed",
                            "Google sign-in error " + e.getStatusCode()
                                    + ". Check the Google Cloud setup steps in this app, "
                                    + "and make sure your account is added as a test user if the "
                                    + "consent screen is still in Testing mode.");
                }
            } else {
                setStatus("Gmail sign-in cancelled.");
            }
        } else if (requestCode == RC_EXPORT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null
                    && pendingExportFile != null) {
                File exportFile = pendingExportFile;
                pendingExportFile = null;
                executor.execute(() -> {
                    try (InputStream in = new FileInputStream(exportFile);
                         OutputStream os = getContentResolver().openOutputStream(data.getData())) {
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = in.read(buffer)) > 0) os.write(buffer, 0, n);
                        main.post(() -> passphraseInput.setText(""));
                        setStatus("Backup file saved (" + (exportFile.length() / 1024)
                                + " KB). Keep it somewhere safe.");
                        toast("Backup file saved");
                    } catch (Exception e) {
                        showDialog("Export failed", String.valueOf(e.getMessage()));
                    } finally {
                        exportFile.delete();
                    }
                });
            } else if (pendingExportFile != null) {
                pendingExportFile.delete();
                pendingExportFile = null;
                setStatus("Export cancelled.");
            }
        } else if (requestCode == RC_RESTORE_FILE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                readRestoreFile(data.getData());
            }
        } else if (requestCode == RC_SMS_ROLE) {
            if (isDefaultSmsApp() && pendingRestoreMessages != null) {
                List<SmsMessage> messages = pendingRestoreMessages;
                pendingRestoreMessages = null;
                doRestore(messages);
            } else {
                pendingRestoreMessages = null;
                showDialog("Restore cancelled",
                        "Android only lets the default SMS app write messages. "
                                + "Restore was cancelled; nothing was changed.");
            }
        }
    }

    private void buildProviderRow() {
        providerRow.removeAllViews();
        for (MailProvider provider : MailProvider.ALL) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(android.view.Gravity.CENTER);
            cell.setPadding(dp(2), dp(4), dp(2), dp(4));
            cell.setLayoutParams(new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView icon = new TextView(this);
            icon.setText(provider.letter);
            icon.setTextSize(20);
            icon.setTypeface(Typeface.DEFAULT_BOLD);
            icon.setTextColor(Color.WHITE);
            icon.setGravity(android.view.Gravity.CENTER);
            int size = dp(44);
            icon.setLayoutParams(new LinearLayout.LayoutParams(size, size));
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(provider.color);
            if (provider == selectedProvider) circle.setStroke(dp(3), TEXT);
            icon.setBackground(circle);
            cell.addView(icon);
            TextView label = text(provider.name, 11, TEXT, provider == selectedProvider);
            label.setGravity(android.view.Gravity.CENTER);
            cell.addView(label);
            cell.setContentDescription("Connect " + provider.name);
            cell.setOnClickListener(v -> selectProvider(provider));
            providerRow.addView(cell);
        }
    }

    private void selectProvider(MailProvider provider) {
        selectedProvider = provider;
        buildProviderRow();
        boolean custom = "custom".equals(provider.id);
        providerHelp.setText(provider.help
                + " Stored encrypted on this phone only; revoke it any time.");
        hostInput.setVisibility(custom ? View.VISIBLE : View.GONE);
        portInput.setVisibility(custom ? View.VISIBLE : View.GONE);
        if (!custom) {
            hostInput.setText(provider.host);
            portInput.setText(String.valueOf(provider.port));
        } else if (hostInput.getText().toString().trim().isEmpty()
                || hostInput.getText().toString().contains("gmail")) {
            hostInput.setText("");
        }
        emailInput.setHint("Your " + provider.name + " email address");
    }

    private MailTransport transport() {
        if (credentialStore.hasCredentials()) {
            return new GmailImapClient(credentialStore.email(), credentialStore.appPassword(),
                    credentialStore.host(), credentialStore.port());
        }
        return new GmailClient(accessToken);
    }

    private boolean gmailConnected() {
        return accessToken != null || credentialStore.hasCredentials();
    }

    private void connectWithAppPassword() {
        if (busy) {
            toast("Please wait for the current task to finish");
            return;
        }
        String email = emailInput.getText().toString().trim();
        String password = appPasswordInput.getText().toString().replace(" ", "").trim();
        if (!email.contains("@")) {
            showDialog("Check your email", "Type your full email address first.");
            return;
        }
        if (password.length() < 8) {
            showDialog("Check the app password",
                    "That looks too short. " + selectedProvider.help
                            + " Your normal mailbox password usually will not work.");
            return;
        }
        String host = hostInput.getText().toString().trim();
        int port;
        try {
            port = Integer.parseInt(portInput.getText().toString().trim());
        } catch (NumberFormatException e) {
            port = 993;
        }
        if (host.isEmpty()) {
            showDialog("IMAP server needed",
                    "Type your provider's IMAP server, e.g. imap.example.com.");
            return;
        }
        final int finalPort = port;
        final MailProvider provider = selectedProvider;
        setBusy(true);
        setStatus("Connecting to " + provider.name + "…");
        executor.execute(() -> {
            try {
                // Validate against the mailbox before saving anything.
                new GmailImapClient(email, password, host, finalPort).listLabels();
                credentialStore.save(email, password, provider.id, host, finalPort);
                main.post(() -> appPasswordInput.setText(""));
                setBusy(false);
                refreshStatuses();
                setStatus("✓ " + provider.name + " connected as " + email + ". Now tap Back up.");
                toast(provider.name + " connected");
            } catch (Exception e) {
                setBusy(false);
                showDialog("Could not connect", String.valueOf(e.getMessage()));
                setStatus("Connect failed: " + e.getMessage());
            }
        });
    }

    private void loadLabels() {
        setBusy(true);
        setStatus("Loading your Gmail labels…");
        executor.execute(() -> {
            try {
                List<GmailClient.Label> labels = transport().listLabels();
                List<String> names = new ArrayList<>();
                for (GmailClient.Label l : labels) {
                    if ("user".equalsIgnoreCase(l.type)) names.add(l.name);
                }
                names.sort(String.CASE_INSENSITIVE_ORDER);
                main.post(() -> {
                    setBusy(false);
                    if (names.isEmpty()) {
                        showDialog("No labels yet",
                                "You have no custom Gmail labels yet. Type a name above and it "
                                        + "will be created during backup.");
                        return;
                    }
                    new AlertDialog.Builder(this)
                            .setTitle("Choose a Gmail label")
                            .setItems(names.toArray(new String[0]), (d, which) -> {
                                labelInput.setText(names.get(which));
                                setStatus("Label selected: " + names.get(which));
                            })
                            .show();
                });
            } catch (Exception e) {
                setBusy(false);
                handleGmailError(e);
            }
        });
    }

    private void handleGmailError(Exception e) {
        if (e instanceof GmailClient.GmailException
                && ((GmailClient.GmailException) e).httpCode == 401) {
            accessToken = null;
            refreshStatuses();
        }
        showDialog("Gmail error", String.valueOf(e.getMessage()));
        setStatus("Error: " + e.getMessage());
    }

    // ---------------- Preview & backup ----------------

    private boolean incrementalSelected() {
        return incrementalCheck.isChecked() && prefs.getLong("lastBackupDate", 0) > 0;
    }

    private List<SmsMessage> readForBackup() {
        if (incrementalSelected()) {
            return SmsStore.readAll(this, prefs.getLong("lastBackupDate", 0),
                    prefs.getLong("lastBackupId", 0));
        }
        return SmsStore.readAll(this, 0, 0);
    }

    private void preview() {
        if (!hasSmsPermission()) {
            requestSmsPermission();
            return;
        }
        setBusy(true);
        setStatus("Counting SMS…");
        executor.execute(() -> {
            try {
                SmsStore.Summary summary = incrementalSelected()
                        ? SmsStore.readSummary(this, prefs.getLong("lastBackupDate", 0),
                                prefs.getLong("lastBackupId", 0))
                        : SmsStore.readSummary(this, 0, 0);
                String range = summary.messageCount == 0 ? "—"
                        : SmsStore.formatDay(summary.earliestDate) + " → "
                        + SmsStore.formatDay(summary.latestDate);
                setBusy(false);
                setStatus("Found " + summary.messageCount + " SMS in "
                        + summary.conversationCount + " conversations (" + range + ")"
                        + (incrementalSelected() ? " since last backup." : " in total."));
                showDialog("Preview",
                        summary.messageCount + " SMS\n"
                                + summary.conversationCount + " conversations\n"
                                + "Date range: " + range + "\n\n"
                                + "Note: MMS picture messages and RCS chats cannot be read by "
                                + "third-party apps, so only SMS is included.");
            } catch (Exception e) {
                setBusy(false);
                showDialog("Could not read SMS", String.valueOf(e.getMessage()));
            }
        });
    }


    private void confirmBackup() {
        if (busy) return;
        if (!hasSmsPermission()) {
            requestSmsPermission();
            return;
        }
        String label = labelInput.getText().toString().trim();
        if (label.isEmpty()) {
            showDialog("Choose a label", "Type a Gmail label name first, e.g. SMS Backup.");
            return;
        }
        String labelError = BackupPlanner.validateLabel(label);
        if (labelError != null) {
            showDialog("Label name not allowed", labelError);
            return;
        }
        boolean fileMode = modeFile.isChecked();
        if (fileMode && encryptCheck.isChecked()
                && passphraseInput.getText().toString().length() < 8) {
            showDialog("Passphrase too short",
                    "Use a passphrase of at least 8 characters, or untick encryption.");
            return;
        }
        String summary = "Back up " + (incrementalSelected() ? "new SMS since last backup" : "ALL SMS")
                + " to Gmail label \"" + label + "\"\n\nMode: "
                + (fileMode ? "private backup file"
                        + (encryptCheck.isChecked() ? " (passphrase-encrypted)" : " (not encrypted)")
                        : "searchable emails, one per conversation")
                + (incrementalSelected() ? "" : "\n\nA full backup can create duplicates in Gmail "
                        + "if you have backed up before. Use \"Only new since last backup\" to avoid that.")
                + "\n\nKeep the app open until it finishes.";
        new AlertDialog.Builder(this)
                .setTitle("Start backup?")
                .setMessage(summary)
                .setPositiveButton("Back up", (d, w) -> {
                    saveOptions();
                    authorize(PendingAction.BACKUP);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }


    private void saveOptions() {
        prefs.edit()
                .putString("label", labelInput.getText().toString().trim())
                .putBoolean("fileMode", modeFile.isChecked())
                .putBoolean("incremental", incrementalCheck.isChecked())
                .putBoolean("encrypt", encryptCheck.isChecked())
                .apply();
    }

    private void startBackup() {
        saveOptions();
        cancelRequested.set(false);
        lastBackupCompleted = false;
        setBusy(true);
        final String labelName = labelInput.getText().toString().trim();
        final boolean fileMode = modeFile.isChecked();
        final boolean encrypt = encryptCheck.isChecked();
        final char[] passphrase = passphraseInput.getText().toString().toCharArray();
        executor.execute(() -> {
            try {
                MailTransport gmail = transport();
                if (fileMode) {
                    // Stream in batches: memory stays flat even for huge inboxes.
                    SmsStore.Summary summary = incrementalSelected()
                            ? SmsStore.readSummary(this, prefs.getLong("lastBackupDate", 0),
                                    prefs.getLong("lastBackupId", 0))
                            : SmsStore.readSummary(this, 0, 0);
                    if (summary.messageCount == 0) {
                        setStatus("Nothing to back up — no SMS found"
                                + (incrementalSelected() ? " since the last backup." : "."));
                        return;
                    }
                    setStatus("Preparing Gmail label \"" + labelName + "\"…");
                    String labelId = gmail.ensureLabel(labelName);
                    backupAsFiles(gmail, labelId, labelName, summary.messageCount,
                            encrypt, passphrase);
                } else {
                    List<SmsMessage> messages = readForBackup();
                    if (messages.isEmpty()) {
                        setStatus("Nothing to back up — no SMS found"
                                + (incrementalSelected() ? " since the last backup." : "."));
                        return;
                    }
                    setStatus("Preparing Gmail label \"" + labelName + "\"…");
                    String labelId = gmail.ensureLabel(labelName);
                    backupAsConversations(gmail, labelId, messages);
                }
            } catch (Exception e) {
                handleGmailError(e);
            } finally {
                Arrays.fill(passphrase, '\0');
                if (lastBackupCompleted) {
                    main.post(() -> passphraseInput.setText(""));
                }
                setBusy(false);
                refreshStatuses();
            }
        });
    }

    private void saveCheckpoint(SmsMessage last) {
        prefs.edit()
                .putLong("lastBackupDate", last.date)
                .putLong("lastBackupId", last.id)
                .putLong("lastBackupAt", System.currentTimeMillis())
                .apply();
    }

    private void backupAsFiles(MailTransport gmail, String labelId, String labelName,
                               int totalCount, boolean encrypt,
                               char[] passphrase) throws Exception {
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date());
        String fileStamp = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
        long sinceDate = incrementalSelected() ? prefs.getLong("lastBackupDate", 0) : 0;
        long sinceId = incrementalSelected() ? prefs.getLong("lastBackupId", 0) : 0;
        int partNumber = 0;
        int doneMessages = 0;
        while (true) {
            if (cancelRequested.get()) {
                setStatus("Backup cancelled. Completed parts are saved in Gmail; "
                        + "resume with \"Only new since last backup\".");
                return;
            }
            List<SmsMessage> batch = SmsStore.readBatch(this, sinceDate, sinceId,
                    BackupPlanner.MAX_MESSAGES_PER_FILE_PART);
            if (batch.isEmpty()) break;
            for (List<SmsMessage> part : BackupPlanner.planFileParts(batch)) {
                if (cancelRequested.get()) {
                    setStatus("Backup cancelled. Completed parts are saved in Gmail; "
                            + "resume with \"Only new since last backup\".");
                    return;
                }
                partNumber++;
                byte[] json = SmsStore.toBackupJson(part, Build.MANUFACTURER + " " + Build.MODEL);
                byte[] attachment = encrypt ? CryptoUtil.encrypt(json, passphrase) : json;
                String fileName = "sms-backup-" + fileStamp + "-part" + partNumber
                        + (encrypt ? ".smsvault" : ".json");
                String body = "SMS Vault backup\n"
                        + "Messages: " + part.size() + " (part " + partNumber + ")\n"
                        + "Date range: " + SmsStore.formatDay(part.get(0).date) + " \u2192 "
                        + SmsStore.formatDay(part.get(part.size() - 1).date) + "\n"
                        + "Device: " + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                        + "Encrypted: " + (encrypt ? "yes (AES-256, passphrase required to restore)" : "no") + "\n"
                        + "SHA-256 of attachment: " + GmailClient.sha256Hex(attachment) + "\n\n"
                        + "To restore: download the attachment, open SMS Vault \u2192 Restore from backup file.";
                byte[] mime = GmailClient.buildAttachmentMessage(
                        "SMS Backup " + stamp + " \u2014 part " + partNumber
                                + " (" + part.size() + " messages)",
                        System.currentTimeMillis(), body, fileName,
                        encrypt ? "application/octet-stream" : "application/json", attachment);
                gmail.insertMessage(mime, labelId, System.currentTimeMillis());
                SmsMessage last = part.get(part.size() - 1);
                saveCheckpoint(last);
                sinceDate = last.date;
                sinceId = last.id;
                doneMessages += part.size();
                setProgress(doneMessages, totalCount);
                setStatus("Uploaded part " + partNumber + " (" + doneMessages + " of "
                        + totalCount + " SMS) to label \"" + labelName + "\".");
                Thread.sleep(120);
            }
            if (batch.size() < BackupPlanner.MAX_MESSAGES_PER_FILE_PART) break;
        }
        lastBackupCompleted = true;
        setStatus("\u2713 Backup complete: " + doneMessages + " SMS in " + partNumber
                + " email(s) under Gmail label \"" + labelName + "\".");
        toast("Backup complete");
    }

    private void backupAsConversations(MailTransport gmail, String labelId,
                                       List<SmsMessage> messages) throws Exception {
        List<List<SmsMessage>> units = BackupPlanner.planConversationUnits(messages);

        int doneMessages = 0;
        for (int i = 0; i < units.size(); i++) {
            if (cancelRequested.get()) {
                setStatus("Backup cancelled after " + i + " of " + units.size()
                        + " emails. Re-running may duplicate the emails already uploaded; "
                        + "no messages are lost.");
                return;
            }
            List<SmsMessage> unit = units.get(i);
            SmsMessage first = unit.get(0);
            String who = first.address.isEmpty() ? "Unknown" : first.address;
            StringBuilder body = new StringBuilder();
            body.append("SMS conversation with ").append(who).append("\n");
            body.append(unit.size()).append(" messages · ")
                    .append(SmsStore.formatDay(first.date)).append(" → ")
                    .append(SmsStore.formatDay(unit.get(unit.size() - 1).date)).append("\n");
            body.append("Backed up by SMS Vault. Search Gmail for a word, number, or date.\n");
            body.append("────────────────────────────────\n\n");
            for (SmsMessage m : unit) {
                body.append(m.isIncoming() ? "◀ " : "▶ ")
                        .append(m.isIncoming() ? who : "Me")
                        .append(" · ").append(SmsStore.formatDate(m.date))
                        .append(" · ").append(m.typeName()).append("\n");
                // Samsung/RCS stores internal "proto:..." data in the subject
                // column; it is not a real subject, so don't show it.
                if (!m.subject.isEmpty() && !m.subject.startsWith("proto:")) {
                    body.append("Subject: ").append(m.subject).append("\n");
                }
                body.append(m.body).append("\n\n");
            }
            long emailDate = unit.get(unit.size() - 1).date;
            byte[] mime = GmailClient.buildTextMessage(
                    "SMS with " + who + " (" + unit.size() + " messages, "
                            + SmsStore.formatDay(first.date) + " – "
                            + SmsStore.formatDay(emailDate) + ")",
                    emailDate, body.toString(), who);
            gmail.insertMessage(mime, labelId, emailDate);
            doneMessages += unit.size();
            setProgress(i + 1, units.size());
            if (i % 5 == 0 || i == units.size() - 1) {
                setStatus("Uploaded " + (i + 1) + " of " + units.size() + " conversation emails ("
                        + doneMessages + " of " + messages.size() + " SMS)…");
            }
            Thread.sleep(120); // stay comfortably under Gmail API quotas
        }
        // Checkpoint only after a fully successful run: no message can be skipped.
        saveCheckpoint(messages.get(messages.size() - 1));
        lastBackupCompleted = true;
        setStatus("✓ Backup complete: " + messages.size() + " SMS in " + units.size()
                + " searchable email(s) under your Gmail label.");
        toast("Backup complete");
    }

    // ---------------- Local export & restore ----------------

    private void exportLocal() {
        if (busy) return;
        if (!hasSmsPermission()) {
            requestSmsPermission();
            return;
        }
        boolean encrypt = encryptCheck.isChecked();
        if (encrypt && passphraseInput.getText().toString().length() < 8) {
            showDialog("Passphrase too short",
                    "Use a passphrase of at least 8 characters, or untick encryption.");
            return;
        }
        saveOptions();
        setBusy(true);
        setStatus("Preparing backup file…");
        final char[] passphrase = passphraseInput.getText().toString().toCharArray();
        executor.execute(() -> {
            File plainFile = null;
            try {
                SmsStore.Summary summary = SmsStore.readSummary(this, 0, 0);
                if (summary.messageCount == 0) {
                    setStatus("No SMS found to export.");
                    setBusy(false);
                    return;
                }
                // Stream to a temp file in batches: flat memory for huge inboxes.
                plainFile = new File(getCacheDir(), "export-plain.tmp");
                try (BufferedOutputStream out = new BufferedOutputStream(
                        new FileOutputStream(plainFile))) {
                    String header = "{\"format\":\"sms-vault-backup\",\"version\":1,"
                            + "\"createdAt\":\"" + SmsStore.isoNow() + "\","
                            + "\"device\":" + org.json.JSONObject.quote(
                                    Build.MANUFACTURER + " " + Build.MODEL) + ","
                            + "\"count\":" + summary.messageCount + ",\"messages\":[";
                    out.write(header.getBytes(StandardCharsets.UTF_8));
                    long sinceDate = 0, sinceId = 0;
                    boolean first = true;
                    int done = 0;
                    while (true) {
                        List<SmsMessage> batch = SmsStore.readBatch(this, sinceDate, sinceId, 3000);
                        if (batch.isEmpty()) break;
                        for (SmsMessage m : batch) {
                            if (!first) out.write(',');
                            first = false;
                            out.write(m.toJson().toString().getBytes(StandardCharsets.UTF_8));
                        }
                        SmsMessage last = batch.get(batch.size() - 1);
                        sinceDate = last.date;
                        sinceId = last.id;
                        done += batch.size();
                        setProgress(done, summary.messageCount);
                        if (batch.size() < 3000) break;
                    }
                    out.write("]}".getBytes(StandardCharsets.UTF_8));
                }
                File exportFile = plainFile;
                if (encrypt) {
                    exportFile = new File(getCacheDir(), "export-encrypted.tmp");
                    try (InputStream in = new FileInputStream(plainFile);
                         OutputStream out = new BufferedOutputStream(
                                 new FileOutputStream(exportFile))) {
                        CryptoUtil.encryptStream(in, out, passphrase);
                    }
                    plainFile.delete();
                    plainFile = null;
                }
                pendingExportFile = exportFile;
                String fileName = "sms-backup-"
                        + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date())
                        + (encrypt ? ".smsvault" : ".json");
                setBusy(false);
                setStatus("Ready: " + summary.messageCount + " SMS. Choose where to save the file.");
                main.post(() -> {
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType(encrypt ? "application/octet-stream" : "application/json");
                    intent.putExtra(Intent.EXTRA_TITLE, fileName);
                    startActivityForResult(intent, RC_EXPORT);
                });
            } catch (Exception e) {
                if (plainFile != null) plainFile.delete();
                setBusy(false);
                showDialog("Export failed", String.valueOf(e.getMessage()));
            } finally {
                Arrays.fill(passphrase, '\0');
            }
        });
    }

    private void pickRestoreFile() {
        if (busy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, RC_RESTORE_FILE);
    }

    private void readRestoreFile(Uri uri) {
        setBusy(true);
        setStatus("Reading backup file…");
        executor.execute(() -> {
            try {
                byte[] data;
                try (InputStream in = getContentResolver().openInputStream(uri);
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                    data = out.toByteArray();
                }
                setBusy(false);
                if (CryptoUtil.isEncrypted(data)) {
                    main.post(() -> promptRestorePassphrase(data));
                } else {
                    List<SmsMessage> messages = SmsStore.fromBackupJson(data);
                    main.post(() -> confirmRestore(messages));
                }
            } catch (Exception e) {
                setBusy(false);
                showDialog("Could not read backup",
                        "Choose an SMS Vault .json or .smsvault backup file.\n\n" + e.getMessage());
            }
        });
    }

    private void promptRestorePassphrase(byte[] encrypted) {
        EditText input = new EditText(this);
        input.setHint("Passphrase");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this)
                .setTitle("Encrypted backup")
                .setMessage("Enter the passphrase used when this backup was created.")
                .setView(input)
                .setPositiveButton("Decrypt", (d, w) -> {
                    char[] passphrase = input.getText().toString().toCharArray();
                    setBusy(true);
                    executor.execute(() -> {
                        try {
                            byte[] json = CryptoUtil.decrypt(encrypted, passphrase);
                            List<SmsMessage> messages = SmsStore.fromBackupJson(json);
                            setBusy(false);
                            main.post(() -> confirmRestore(messages));
                        } catch (Exception e) {
                            setBusy(false);
                            showDialog("Decryption failed",
                                    "Wrong passphrase, or the file is damaged.");
                        } finally {
                            Arrays.fill(passphrase, '\0');
                        }
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private boolean isDefaultSmsApp() {
        return getPackageName().equals(Telephony.Sms.getDefaultSmsPackage(this));
    }

    private void confirmRestore(List<SmsMessage> messages) {
        if (messages.isEmpty()) {
            showDialog("Restore", "This backup contains no messages.");
            return;
        }
        long min = Long.MAX_VALUE, max = 0;
        for (SmsMessage m : messages) {
            min = Math.min(min, m.date);
            max = Math.max(max, m.date);
        }
        String message = "Restore " + messages.size() + " SMS ("
                + SmsStore.formatDay(min) + " → " + SmsStore.formatDay(max) + ") to this phone?\n\n"
                + "Duplicates already on the phone are skipped.\n\n"
                + (isDefaultSmsApp()
                        ? "SMS Vault is currently the default SMS app. Remember to switch back afterwards."
                        : "Android will ask you to make SMS Vault the temporary default SMS app — "
                        + "this is the only way any app may write SMS. Switch back to your usual "
                        + "messaging app immediately after restoring.");
        new AlertDialog.Builder(this)
                .setTitle("Restore SMS?")
                .setMessage(message)
                .setPositiveButton("Restore", (d, w) -> {
                    if (isDefaultSmsApp()) {
                        doRestore(messages);
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        RoleManager roleManager = getSystemService(RoleManager.class);
                        if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                            pendingRestoreMessages = messages;
                            startActivityForResult(
                                    roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS),
                                    RC_SMS_ROLE);
                        } else {
                            showDialog("Restore unavailable",
                                    "This device does not allow changing the default SMS app.");
                        }
                    } else {
                        pendingRestoreMessages = messages;
                        Intent intent = new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT);
                        intent.putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, getPackageName());
                        startActivityForResult(intent, RC_SMS_ROLE);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void doRestore(List<SmsMessage> messages) {
        setBusy(true);
        setStatus("Restoring " + messages.size() + " SMS…");
        executor.execute(() -> {
            try {
                int[] result = SmsStore.restore(this, messages,
                        done -> setProgress(done, messages.size()));
                setBusy(false);
                setStatus("✓ Restore complete: " + result[0] + " added, "
                        + result[1] + " skipped (already present).");
                main.post(() -> new AlertDialog.Builder(this)
                        .setTitle("Restore complete")
                        .setMessage(result[0] + " messages added, " + result[1]
                                + " skipped as duplicates.\n\nImportant: switch your default SMS app "
                                + "back to your usual messaging app now, so new messages arrive there.")
                        .setPositiveButton("Open default-apps settings", (d, w) -> {
                            try {
                                startActivity(new Intent(
                                        Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
                            } catch (Exception e) {
                                startActivity(new Intent(Settings.ACTION_SETTINGS));
                            }
                        })
                        .setNegativeButton("Later", null)
                        .show());
            } catch (Exception e) {
                setBusy(false);
                showDialog("Restore failed", String.valueOf(e.getMessage())
                        + "\n\nMake sure SMS Vault is the default SMS app during restore.");
            }
        });
    }

    // ---------------- Security, setup, disconnect ----------------

    private String signingSha1() {
        try {
            PackageInfo info;
            byte[] cert;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info = getPackageManager().getPackageInfo(getPackageName(),
                        PackageManager.GET_SIGNING_CERTIFICATES);
                Signature[] signatures = info.signingInfo.getApkContentsSigners();
                cert = signatures[0].toByteArray();
            } else {
                info = getPackageManager().getPackageInfo(getPackageName(),
                        PackageManager.GET_SIGNATURES);
                cert = info.signatures[0].toByteArray();
            }
            byte[] hash = MessageDigest.getInstance("SHA-1").digest(cert);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < hash.length; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format(Locale.US, "%02X", hash[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "(unavailable)";
        }
    }

    private void showSetupSteps() {
        showDialog("Google Cloud setup (one time, ~5 min)",
                "Google requires every app that touches Gmail to be registered. "
                        + "For personal use you register it under your own Google account — free.\n\n"
                        + "1. On a computer, open console.cloud.google.com and sign in with the "
                        + "Gmail account you will back up to.\n"
                        + "2. Top bar → project picker → New Project → name it \"SMS Vault\" → Create. "
                        + "Then select that project.\n"
                        + "3. Left menu → APIs & Services → Library → search \"Gmail API\" → Enable.\n"
                        + "4. APIs & Services → OAuth consent screen (\"Google Auth Platform\") → "
                        + "Get started. App name: SMS Vault. User support email: yours. "
                        + "Audience: External. Contact email: yours. Finish.\n"
                        + "5. Audience page → Test users → Add users → add your own Gmail address. "
                        + "(While in Testing, only test users can connect — that's you.)\n"
                        + "6. Clients page → Create client → Application type: Android. "
                        + "Name: SMS Vault Android.\n"
                        + "7. Package name: " + getPackageName() + "\n"
                        + "8. SHA-1 certificate fingerprint: use \"Copy SHA-1\" in this app and paste it.\n"
                        + "9. Create. You do NOT need to copy any client ID into the app.\n"
                        + "10. Back in SMS Vault: Grant SMS permission → Connect Gmail → pick your "
                        + "account → approve. If Google shows \"unverified app\", tap Advanced → "
                        + "Go to SMS Vault — expected for your own personal registration.\n\n"
                        + "Note: in Testing mode Google may ask you to reconnect about every 7 days. "
                        + "Publishing the consent screen to Production (still unverified, max 100 users) "
                        + "avoids that; public distribution needs Google's restricted-scope verification.");
    }

    private void showPrivacy() {
        showDialog("Privacy & security",
                "What SMS Vault accesses:\n"
                        + "• Your SMS, only after you grant permission and tap Back up / Export.\n"
                        + "• Gmail, only through Google sign-in, with two least-privilege permissions: "
                        + "add messages to your mailbox, and see/edit labels.\n\n"
                        + "What it CANNOT do:\n"
                        + "• Read, search, send, or delete your email.\n"
                        + "• See your Gmail password (sign-in happens on Google's screen).\n"
                        + "• Send anything to the developer — there is no server, no analytics, "
                        + "no ads, no trackers.\n\n"
                        + "How data is protected:\n"
                        + "• HTTPS only (cleartext traffic is disabled); backups go to "
                        + "Google's Gmail API at googleapis.com.\n"
                        + "• The Gmail access token is kept in memory only and discarded when the "
                        + "app closes or you disconnect.\n"
                        + "• Optional AES-256 passphrase encryption for backup files; the passphrase "
                        + "is never stored.\n"
                        + "• App data is excluded from Android cloud backup and device transfer.\n\n"
                        + "Limits:\n"
                        + "• MMS picture messages and RCS chats cannot be read by third-party apps "
                        + "and are not backed up.\n"
                        + "• Searchable-email backups are readable by anyone with access to your "
                        + "Gmail account — protect it with a strong password and 2-step verification. "
                        + "For maximum privacy use encrypted backup-file mode.\n\n"
                        + "Revoke access any time at myaccount.google.com/permissions.");
    }

    private void disconnect() {
        if (busy) {
            toast("Please wait for the current task to finish");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Disconnect & clear local data?")
                .setMessage("This forgets the Gmail session on this phone and clears the saved "
                        + "label, options, and last-backup checkpoint (so the next backup is a full "
                        + "backup). Emails already in Gmail are not touched.\n\n"
                        + "To fully revoke access, also remove the app at "
                        + "myaccount.google.com/permissions and delete its app password at "
                        + "myaccount.google.com/apppasswords.")
                .setPositiveButton("Disconnect", (d, w) -> {
                    accessToken = null;
                    prefs.edit().clear().apply();
                    labelInput.setText("SMS Backup");
                    incrementalCheck.setChecked(false);
                    refreshStatuses();
                    setStatus("Disconnected. Local data cleared.");
                })
                .setNeutralButton("Revoke on Google", (d, w) ->
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://myaccount.google.com/permissions"))))
                .setNegativeButton("Cancel", null)
                .show();
    }
}
