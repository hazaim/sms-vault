package com.haz.smsvault;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.SSLSocketFactory;

/**
 * Gmail over IMAP using a Google app password — no Google Cloud project or
 * OAuth client registration needed. Gmail labels appear as IMAP folders;
 * APPENDing a message to a label folder files it under that label.
 *
 * Note: an app password grants full mailbox access (unlike the OAuth mode's
 * insert-only scopes). It is stored encrypted with an Android Keystore key
 * and can be revoked any time at myaccount.google.com/apppasswords.
 */
public class GmailImapClient implements MailTransport {
    private final String email;
    private final String appPassword;
    private final String host;
    private final int port;
    private final boolean useTls;

    public GmailImapClient(String email, String appPassword) {
        this(email, appPassword, "imap.gmail.com", 993, true);
    }

    public GmailImapClient(String email, String appPassword, String host, int port) {
        this(email, appPassword, host, port, true);
    }

    /** Package-private constructor so unit tests can use a local mock server. */
    GmailImapClient(String email, String appPassword, String host, int port, boolean useTls) {
        this.email = email;
        this.appPassword = appPassword;
        this.host = host;
        this.port = port;
        this.useTls = useTls;
    }

    private static class Session implements AutoCloseable {
        final Socket socket;
        final BufferedReader in;
        final BufferedWriter out;
        final OutputStream rawOut;
        int tag = 0;

        Session(Socket socket) throws IOException {
            this.socket = socket;
            this.in = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.UTF_8));
            this.rawOut = socket.getOutputStream();
            this.out = new BufferedWriter(new OutputStreamWriter(rawOut, StandardCharsets.UTF_8));
        }

        /** Sends a command, returns all response lines; throws on NO/BAD. */
        List<String> command(String command) throws IOException {
            String tag = "A" + (++this.tag);
            out.write(tag + " " + command + "\r\n");
            out.flush();
            return readUntilTagged(tag);
        }

        List<String> readUntilTagged(String tag) throws IOException {
            List<String> lines = new ArrayList<>();
            String line;
            while ((line = in.readLine()) != null) {
                lines.add(line);
                if (line.startsWith(tag + " ")) {
                    if (line.startsWith(tag + " OK")) return lines;
                    throw new IOException(friendly(line));
                }
            }
            throw new IOException("Connection to the mailbox closed unexpectedly. "
                    + "Check your internet connection and try again.");
        }

        private String friendly(String line) {
            String lower = line.toLowerCase(Locale.US);
            if (lower.contains("auth") || lower.contains("credentials")
                    || lower.contains("login") || lower.contains("password")) {
                return "The mailbox rejected the app password. Create a fresh app "
                        + "password in your provider's account security settings "
                        + "(for Gmail: myaccount.google.com/apppasswords, 2-Step "
                        + "Verification on) and paste it exactly, without spaces.";
            }
            return "Mailbox IMAP error: " + line;
        }

        @Override public void close() {
            try {
                out.write("A999 LOGOUT\r\n");
                out.flush();
            } catch (Exception ignored) {}
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private Session cachedSession;
    private int insertsOnSession = 0;
    private static final int MAX_INSERTS_PER_CONNECTION = 25;

    /** Reuses one IMAP connection across a backup run. */
    private synchronized Session session() throws IOException {
        if (cachedSession == null) cachedSession = connect();
        return cachedSession;
    }

    private synchronized void dropSession() {
        if (cachedSession != null) {
            cachedSession.close();
            cachedSession = null;
        }
    }

    private Session connect() throws IOException {
        Socket socket;
        try {
            socket = useTls
                    ? SSLSocketFactory.getDefault().createSocket(host, port)
                    : new Socket(host, port);
        } catch (IOException e) {
            throw new IOException("Network problem connecting to Gmail. Check your "
                    + "internet connection and try again.", e);
        }
        socket.setSoTimeout(60_000);
        Session session = new Session(socket);
        String greeting = session.in.readLine();
        if (greeting == null || !greeting.startsWith("* OK")) {
            session.close();
            throw new IOException("Gmail IMAP did not greet properly: " + greeting);
        }
        session.command("LOGIN " + quote(email) + " " + quote(appPassword));
        return session;
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /** IMAP modified UTF-7 encoding for mailbox names. */
    static String encodeMailbox(String name) {
        StringBuilder out = new StringBuilder();
        StringBuilder run = new StringBuilder();
        for (int i = 0; i <= name.length(); i++) {
            char c = i < name.length() ? name.charAt(i) : 0;
            boolean printable = c >= 0x20 && c <= 0x7e && c != '&';
            if (!printable && c != 0 && c != '&') {
                run.append(c);
                continue;
            }
            if (run.length() > 0) {
                String b64 = java.util.Base64.getEncoder()
                        .encodeToString(run.toString().getBytes(StandardCharsets.UTF_16BE))
                        .replace('/', ',').replace("=", "");
                out.append('&').append(b64).append('-');
                run.setLength(0);
            }
            if (c == '&') out.append("&-");
            else if (c != 0) out.append(c);
        }
        return out.toString();
    }

    @Override
    public List<GmailClient.Label> listLabels() throws Exception {
        Session s = session();
        try {
            List<String> lines = s.command("LIST \"\" \"*\"");
            List<GmailClient.Label> labels = new ArrayList<>();
            for (String line : lines) {
                if (!line.startsWith("* LIST")) continue;
                int lastQuote = line.lastIndexOf('"');
                int prevQuote = lastQuote > 0 ? line.lastIndexOf('"', lastQuote - 1) : -1;
                if (prevQuote < 0) continue;
                String name = line.substring(prevQuote + 1, lastQuote);
                if (name.equalsIgnoreCase("INBOX") || name.startsWith("[Gmail]")) continue;
                GmailClient.Label label = new GmailClient.Label();
                label.id = name;
                label.name = name;
                label.type = "user";
                labels.add(label);
            }
            labels.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
            return labels;
        } catch (IOException e) {
            dropSession();
            throw e;
        }
    }

    @Override
    public String ensureLabel(String labelName) throws Exception {
        Session s = session();
        try {
            String[] parts = labelName.split("/");
            StringBuilder path = new StringBuilder();
            for (String part : parts) {
                if (path.length() > 0) path.append('/');
                path.append(part);
                try {
                    s.command("CREATE " + quote(encodeMailbox(path.toString())));
                } catch (IOException e) {
                    String msg = String.valueOf(e.getMessage()).toLowerCase(Locale.US);
                    if (!msg.contains("already")) throw e;
                }
            }
            return labelName;
        } catch (IOException e) {
            dropSession();
            throw e;
        }
    }

    @Override
    public String insertMessage(byte[] mime, String labelId, long dateMillis) throws Exception {
        // Gmail periodically aborts long IMAP sessions during bulk APPEND.
        // Reconnect and retry the same message instead of failing the backup.
        // (If the abort happened after Gmail stored it, one duplicate email
        // is possible — far better than restarting the whole backup.)
        IOException lastError = null;
        long[] backoffMs = {0, 2_000, 5_000, 10_000};
        for (int attempt = 0; attempt < backoffMs.length; attempt++) {
            if (backoffMs[attempt] > 0) Thread.sleep(backoffMs[attempt]);
            try {
                String result = insertOnce(mime, labelId, dateMillis);
                if (++insertsOnSession >= MAX_INSERTS_PER_CONNECTION) {
                    dropSession();
                    insertsOnSession = 0;
                }
                return result;
            } catch (IOException e) {
                lastError = e;
                dropSession();
                insertsOnSession = 0;
                String msg = String.valueOf(e.getMessage()).toLowerCase(Locale.US);
                if (msg.contains("app password") || msg.contains("rejected")) throw e;
            }
        }
        throw new IOException("The mailbox kept closing the connection during upload. "
                + "Check your internet connection and tap Back up again — "
                + "already-uploaded emails are safe in your mailbox.", lastError);
    }

    private String insertOnce(byte[] mime, String labelId, long dateMillis) throws Exception {
        Session s = session();
        try {
            SimpleDateFormat fmt = new SimpleDateFormat("dd-MMM-yyyy HH:mm:ss Z", Locale.US);
            fmt.setTimeZone(TimeZone.getTimeZone("GMT"));
            String tag = "A" + (++s.tag);
            s.out.write(tag + " APPEND " + quote(encodeMailbox(labelId))
                    + " (\\Seen) \"" + fmt.format(new Date(dateMillis)) + "\" {"
                    + mime.length + "}\r\n");
            s.out.flush();
            String continuation = s.in.readLine();
            if (continuation == null || !continuation.startsWith("+")) {
                // Server may have answered with a tagged error instead.
                List<String> lines = new ArrayList<>();
                if (continuation != null) lines.add(continuation);
                if (continuation != null && continuation.startsWith(tag + " ")) {
                    throw new IOException(s.friendly(continuation));
                }
                lines.addAll(s.readUntilTagged(tag));
                throw new IOException("Gmail did not accept the message upload.");
            }
            s.rawOut.write(mime);
            s.rawOut.write("\r\n".getBytes(StandardCharsets.US_ASCII));
            s.rawOut.flush();
            s.readUntilTagged(tag);
            return "";
        } catch (IOException e) {
            dropSession();
            throw e;
        }
    }
}
