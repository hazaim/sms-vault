package com.haz.smsvault;

/** Known mailbox providers with their IMAP settings and app-password help. */
public final class MailProvider {
    public final String id;
    public final String name;
    public final String letter;
    public final int color;
    public final String host;
    public final int port;
    public final String help;

    private MailProvider(String id, String name, String letter, int color,
                         String host, int port, String help) {
        this.id = id; this.name = name; this.letter = letter; this.color = color;
        this.host = host; this.port = port; this.help = help;
    }

    public static final MailProvider[] ALL = {
        new MailProvider("gmail", "Gmail", "G", 0xFFD93025, "imap.gmail.com", 993,
            "Create a 16-letter app password at myaccount.google.com/apppasswords "
            + "(2-Step Verification must be on), then paste it here."),
        new MailProvider("yahoo", "Yahoo", "Y", 0xFF6001D2, "imap.mail.yahoo.com", 993,
            "Create an app password at login.yahoo.com/account/security "
            + "(Generate app password), then paste it here. Your normal Yahoo "
            + "password will not work."),
        new MailProvider("outlook", "Outlook", "O", 0xFF0072C6, "outlook.office365.com", 993,
            "Use your Outlook.com / Hotmail address. Note: Microsoft has "
            + "disabled app-password IMAP for many personal accounts, so this "
            + "may be rejected; work/school accounts usually work."),
        new MailProvider("icloud", "iCloud", "i", 0xFF555555, "imap.mail.me.com", 993,
            "Create an app-specific password at appleid.apple.com "
            + "(Sign-In and Security > App-Specific Passwords), then paste it here."),
        new MailProvider("aol", "AOL", "A", 0xFF00C4FF, "imap.aol.com", 993,
            "Create an app password in AOL Account Security, then paste it here."),
        new MailProvider("zoho", "Zoho", "Z", 0xFFE42527, "imap.zoho.com", 993,
            "Enable IMAP in Zoho Mail settings and create an app password "
            + "(Zoho accounts > Security > App Passwords), then paste it here."),
        new MailProvider("custom", "Other", "@", 0xFF3A6EA5, "", 993,
            "Type your email address and your provider's IMAP server below "
            + "(usually imap.yourdomain.com, port 993). Use an app password "
            + "if your provider offers one."),
    };

    public static MailProvider byId(String id) {
        for (MailProvider p : ALL) if (p.id.equals(id)) return p;
        return ALL[0];
    }
}
