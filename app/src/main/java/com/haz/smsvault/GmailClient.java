package com.haz.smsvault;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Minimal Gmail API client over HTTPS.
 *
 * Least-privilege scopes used by the app:
 *   gmail.insert  - add messages to the mailbox (cannot read/send/delete mail)
 *   gmail.labels  - list/create labels
 *
 * The access token lives only in memory; it is never written to storage.
 */
public class GmailClient implements MailTransport {
    public static final String SCOPE_INSERT = "https://www.googleapis.com/auth/gmail.insert";
    public static final String SCOPE_LABELS = "https://www.googleapis.com/auth/gmail.labels";

    private static final String API = "https://gmail.googleapis.com/gmail/v1/users/me";
    private final String accessToken;
    private final String apiBase;

    public GmailClient(String accessToken) {
        this(accessToken, API);
    }

    /** Package-private constructor so unit tests can use a local mock server. */
    GmailClient(String accessToken, String apiBase) {
        this.accessToken = accessToken;
        this.apiBase = apiBase;
    }

    public static class GmailException extends Exception {
        public final int httpCode;
        public GmailException(int httpCode, String message) {
            super(message);
            this.httpCode = httpCode;
        }
    }

    public static class Label {
        public String id;
        public String name;
        public String type;
    }

    public List<Label> listLabels() throws Exception {
        JSONObject resp = request("GET", apiBase + "/labels", null);
        List<Label> out = new ArrayList<>();
        JSONArray arr = resp.optJSONArray("labels");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Label l = new Label();
                l.id = o.optString("id");
                l.name = o.optString("name");
                l.type = o.optString("type");
                out.add(l);
            }
        }
        return out;
    }

    /** Returns the id of the named user label, creating it if needed. */
    public String ensureLabel(String name) throws Exception {
        // Create parent labels first for nested names like "Backup/SMS".
        int slash = name.lastIndexOf('/');
        if (slash > 0) {
            ensureLabel(name.substring(0, slash));
        }
        for (Label l : listLabels()) {
            if ("user".equalsIgnoreCase(l.type) && name.equalsIgnoreCase(l.name)) {
                return l.id;
            }
        }
        JSONObject body = new JSONObject();
        body.put("name", name);
        body.put("labelListVisibility", "labelShow");
        body.put("messageListVisibility", "show");
        try {
            JSONObject resp = request("POST", apiBase + "/labels", body);
            return resp.getString("id");
        } catch (GmailException e) {
            // Race: label created between list and create. Look again.
            if (e.httpCode == 409) {
                for (Label l : listLabels()) {
                    if (name.equalsIgnoreCase(l.name)) return l.id;
                }
            }
            throw e;
        }
    }

    /**
     * Inserts one RFC 822 message directly into the mailbox under the label.
     * This does not send email. Returns the Gmail message id.
     */
    public String insertMessage(byte[] mimeMessage, String labelId, long internalDateMillis)
            throws Exception {
        JSONObject body = new JSONObject();
        body.put("raw", Base64.encodeToString(mimeMessage,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING));
        JSONArray labelIds = new JSONArray();
        labelIds.put(labelId);
        body.put("labelIds", labelIds);
        // The MIME Date header carries internalDateMillis; dateHeader tells Gmail
        // to use it as the message date (so conversations sort by last message).
        String url = apiBase + "/messages?internalDateSource=dateHeader";
        Exception last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                JSONObject resp = request("POST", url, body);
                return resp.optString("id", "");
            } catch (GmailException e) {
                last = e;
                if (e.httpCode == 429 || e.httpCode >= 500) {
                    Thread.sleep(1000L << attempt); // 1s, 2s, 4s backoff
                    continue;
                }
                throw e;
            }
        }
        throw last;
    }

    private JSONObject request(String method, String url, JSONObject jsonBody) throws Exception {
        try {
            return requestInternal(method, url, jsonBody);
        } catch (java.io.IOException e) {
            throw new GmailException(0, "Network problem talking to Gmail ("
                    + e.getClass().getSimpleName()
                    + (e.getMessage() != null ? ": " + e.getMessage() : "")
                    + "). Check your connection and try again; completed parts are "
                    + "already saved, resume with \"Only new since last backup\".");
        }
    }

    private JSONObject requestInternal(String method, String url, JSONObject jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(30_000);
        conn.setReadTimeout(120_000);
        conn.setRequestProperty("Authorization", "Bearer " + accessToken);
        conn.setRequestProperty("Accept", "application/json");
        if (jsonBody != null) {
            byte[] payload = jsonBody.toString().getBytes(StandardCharsets.UTF_8);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload);
            }
        }
        int code = conn.getResponseCode();
        InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        String text = readAll(stream);
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new GmailException(code, friendlyError(code, text));
        }
        return text.isEmpty() ? new JSONObject() : new JSONObject(text);
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    private static String friendlyError(int code, String body) {
        String detail = "";
        try {
            JSONObject err = new JSONObject(body).optJSONObject("error");
            if (err != null) detail = err.optString("message", "");
        } catch (Exception ignored) {
        }
        switch (code) {
            case 401:
                return "Gmail sign-in expired or was revoked. Tap \"Connect Gmail\" again. " + detail;
            case 403:
                return "Gmail refused the request (403). Check that the Gmail API is enabled in "
                        + "your Google Cloud project and that you approved both permissions. " + detail;
            case 429:
                return "Gmail rate limit reached. Wait a few minutes, then resume with "
                        + "\"Only new since last backup\". " + detail;
            default:
                return "Gmail API error " + code + ". " + detail;
        }
    }

    // ---------- MIME building ----------

    private static String encodeHeader(String value) {
        // RFC 2047 encoded-words. Each encoded-word must be <= 75 chars, so the
        // value is split into chunks of at most 45 UTF-8 bytes (60 base64 chars)
        // without splitting a multi-byte character, folded with CRLF + space.
        // Base64-encoding the whole value also neutralises any CR/LF in it, so a
        // crafted SMS address cannot inject extra email headers.
        StringBuilder out = new StringBuilder();
        StringBuilder chunk = new StringBuilder();
        int chunkBytes = 0;
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            int chBytes = ch.getBytes(StandardCharsets.UTF_8).length;
            if (chunkBytes + chBytes > 45 && chunk.length() > 0) {
                appendEncodedWord(out, chunk.toString());
                chunk.setLength(0);
                chunkBytes = 0;
            }
            chunk.append(ch);
            chunkBytes += chBytes;
            i += Character.charCount(cp);
        }
        if (chunk.length() > 0 || out.length() == 0) {
            appendEncodedWord(out, chunk.toString());
        }
        return out.toString();
    }

    private static void appendEncodedWord(StringBuilder out, String chunk) {
        if (out.length() > 0) out.append("\r\n ");
        out.append("=?UTF-8?B?")
                .append(Base64.encodeToString(
                        chunk.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP))
                .append("?=");
    }

    private static String rfc2822Date(long millis) {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss Z", Locale.US);
        f.setTimeZone(TimeZone.getDefault());
        return f.format(new Date(millis));
    }

    private static String base64Wrap(byte[] data) {
        // Android's Base64.DEFAULT wraps at 76 chars with bare LF; MIME needs CRLF.
        String wrapped = Base64.encodeToString(data, Base64.DEFAULT);
        return wrapped.replace("\r\n", "\n").replace("\n", "\r\n");
    }

    /** Deterministic ID so duplicate uploads can be recognised/deduped. */
    static String messageHash(String subject, long dateMillis, String body) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((subject + "|" + dateMillis + "|" + body)
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 16; i++) hex.append(String.format("%02x", digest[i]));
            return hex.toString();
        } catch (Exception e) {
            return Long.toHexString(dateMillis);
        }
    }

    /** Display name: plain if safe ASCII (56321, AT-AIRTEL-S), else encoded-word. */
    static String encodeDisplayName(String name) {
        if (name.matches("[A-Za-z0-9 .+_\\-]+")) return name;
        return encodeHeader(name);
    }

    /** Plain-text email (used for searchable per-conversation backups). */
    public static byte[] buildTextMessage(String subject, long dateMillis, String textBody) {
        return buildTextMessage(subject, dateMillis, textBody, "SMS Vault");
    }

    /**
     * Plain-text email whose From display name is the actual SMS sender, so
     * Gmail's list shows e.g. "56321" or "AT-AIRTEL-S" instead of "SMS Vault".
     * The address part stays a local placeholder; the name is header-encoded,
     * so a crafted sender ID cannot inject extra headers.
     */
    public static byte[] buildTextMessage(String subject, long dateMillis, String textBody,
                                          String fromName) {
        StringBuilder sb = new StringBuilder();
        String safeName = (fromName == null || fromName.trim().isEmpty())
                ? "SMS Vault" : fromName.trim();
        sb.append("From: ").append(encodeDisplayName(safeName))
                .append(" <sms-vault@localhost>\r\n");
        sb.append("X-SMS-Sender: ").append(encodeDisplayName(safeName)).append("\r\n");
        sb.append("Message-ID: <smsvault-").append(messageHash(subject, dateMillis, textBody))
                .append("@localhost>\r\n");
        sb.append("To: me\r\n");
        sb.append("Subject: ").append(encodeHeader(subject)).append("\r\n");
        sb.append("Date: ").append(rfc2822Date(dateMillis)).append("\r\n");
        sb.append("MIME-Version: 1.0\r\n");
        sb.append("Content-Type: text/plain; charset=UTF-8\r\n");
        sb.append("Content-Transfer-Encoding: base64\r\n");
        sb.append("X-SMS-Vault: 1\r\n\r\n");
        sb.append(base64Wrap(textBody.getBytes(StandardCharsets.UTF_8)));
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    /** Email with one attachment (used for backup-file mode). */
    public static byte[] buildAttachmentMessage(String subject, long dateMillis, String textBody,
                                                String fileName, String mimeType, byte[] attachment) {
        String boundary = "smsvault_" + Long.toHexString(System.nanoTime());
        StringBuilder sb = new StringBuilder();
        sb.append("From: SMS Vault <sms-vault@localhost>\r\n");
        sb.append("To: me\r\n");
        sb.append("Subject: ").append(encodeHeader(subject)).append("\r\n");
        sb.append("Date: ").append(rfc2822Date(dateMillis)).append("\r\n");
        sb.append("MIME-Version: 1.0\r\n");
        sb.append("Content-Type: multipart/mixed; boundary=\"").append(boundary).append("\"\r\n");
        sb.append("X-SMS-Vault: 1\r\n\r\n");
        sb.append("--").append(boundary).append("\r\n");
        sb.append("Content-Type: text/plain; charset=UTF-8\r\n");
        sb.append("Content-Transfer-Encoding: base64\r\n\r\n");
        sb.append(base64Wrap(textBody.getBytes(StandardCharsets.UTF_8))).append("\r\n");
        sb.append("--").append(boundary).append("\r\n");
        sb.append("Content-Type: ").append(mimeType).append("; name=\"").append(fileName).append("\"\r\n");
        sb.append("Content-Disposition: attachment; filename=\"").append(fileName).append("\"\r\n");
        sb.append("Content-Transfer-Encoding: base64\r\n\r\n");
        sb.append(base64Wrap(attachment)).append("\r\n");
        sb.append("--").append(boundary).append("--\r\n");
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    public static String sha256Hex(byte[] data) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : hash) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }
}
