import com.haz.smsvault.CryptoUtil;
import com.haz.smsvault.GmailClient;
import com.haz.smsvault.SmsMessage;
import com.haz.smsvault.SmsStore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Plain-JVM test suite (positive + negative) for the app's core logic:
 * encryption, backup JSON format, and Gmail MIME construction.
 * Run with tests/run-tests.sh. Exits non-zero on any failure.
 */
public class TestSuite {
    private static int passed = 0, failed = 0;
    private static final List<String> failures = new ArrayList<>();

    private interface Body { void run() throws Exception; }

    private static void test(String name, Body body) {
        try {
            body.run();
            passed++;
            System.out.println("PASS  " + name);
        } catch (Throwable t) {
            failed++;
            failures.add(name + " -> " + t);
            System.out.println("FAIL  " + name + " -> " + t);
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void expectThrows(String what, Body body) throws Exception {
        try {
            body.run();
        } catch (Exception expected) {
            return;
        }
        throw new AssertionError("expected exception for " + what + " but none was thrown");
    }

    private static SmsMessage msg(long id, String address, String body, int type, long date) {
        SmsMessage m = new SmsMessage();
        m.id = id;
        m.threadId = 7;
        m.address = address;
        m.body = body;
        m.type = type;
        m.date = date;
        m.read = 1;
        return m;
    }

    public static void main(String[] args) throws Exception {
        // ---------- Crypto: positive ----------
        test("crypto round-trip (unicode)", () -> {
            byte[] plain = "{\"m\":\"héllo ✓ SMS\"}".getBytes(StandardCharsets.UTF_8);
            byte[] enc = CryptoUtil.encrypt(plain, "correct horse battery".toCharArray());
            check(CryptoUtil.isEncrypted(enc), "magic header not detected");
            check(Arrays.equals(plain, CryptoUtil.decrypt(enc, "correct horse battery".toCharArray())),
                    "round-trip mismatch");
        });
        test("crypto round-trip (empty + 1MB)", () -> {
            check(CryptoUtil.decrypt(CryptoUtil.encrypt(new byte[0], "password123".toCharArray()),
                    "password123".toCharArray()).length == 0, "empty mismatch");
            byte[] big = new byte[1_000_000];
            for (int i = 0; i < big.length; i++) big[i] = (byte) (i * 31);
            check(Arrays.equals(big, CryptoUtil.decrypt(
                    CryptoUtil.encrypt(big, "password123".toCharArray()),
                    "password123".toCharArray())), "1MB mismatch");
        });
        test("crypto uses random salt/IV (same input encrypts differently)", () -> {
            byte[] a = CryptoUtil.encrypt("same".getBytes(StandardCharsets.UTF_8), "password123".toCharArray());
            byte[] b = CryptoUtil.encrypt("same".getBytes(StandardCharsets.UTF_8), "password123".toCharArray());
            check(!Arrays.equals(a, b), "ciphertexts identical - salt/IV not random");
        });

        // ---------- Crypto: negative ----------
        test("NEGATIVE wrong passphrase rejected", () -> {
            byte[] enc = CryptoUtil.encrypt("secret".getBytes(StandardCharsets.UTF_8),
                    "right passphrase".toCharArray());
            expectThrows("wrong passphrase",
                    () -> CryptoUtil.decrypt(enc, "wrong passphrase".toCharArray()));
        });
        test("NEGATIVE tampered ciphertext rejected (GCM auth)", () -> {
            byte[] enc = CryptoUtil.encrypt("secret data here".getBytes(StandardCharsets.UTF_8),
                    "password123".toCharArray());
            enc[enc.length - 1] ^= 0x01;
            expectThrows("tampered ciphertext",
                    () -> CryptoUtil.decrypt(enc, "password123".toCharArray()));
        });
        test("NEGATIVE truncated / garbage / plain JSON not accepted as encrypted", () -> {
            check(!CryptoUtil.isEncrypted(null), "null detected as encrypted");
            check(!CryptoUtil.isEncrypted(new byte[0]), "empty detected as encrypted");
            check(!CryptoUtil.isEncrypted("{\"format\":\"sms-vault-backup\"}".getBytes(StandardCharsets.UTF_8)),
                    "plain JSON detected as encrypted");
            byte[] enc = CryptoUtil.encrypt("x".getBytes(StandardCharsets.UTF_8), "password123".toCharArray());
            byte[] truncated = Arrays.copyOf(enc, enc.length - 5);
            expectThrows("truncated file", () -> CryptoUtil.decrypt(truncated, "password123".toCharArray()));
            expectThrows("garbage file", () -> CryptoUtil.decrypt(
                    "not a backup at all, just text......".getBytes(StandardCharsets.UTF_8),
                    "password123".toCharArray()));
        });

        // ---------- Backup JSON: positive ----------
        test("backup JSON round-trip (unicode, empty body, all types)", () -> {
            List<SmsMessage> in = Arrays.asList(
                    msg(1, "+919999999999", "OTP is 123456 ✓", 1, 1700000000000L),
                    msg(2, "+919999999999", "", 2, 1700000060000L),
                    msg(3, "VM-BANK", "line1\nline2\r\nline3 \"quoted\" \\ backslash", 1, 1700000120000L),
                    msg(4, "", "draft with no address", 3, 1700000180000L));
            byte[] json = SmsStore.toBackupJson(in, "Test Phone");
            List<SmsMessage> out = SmsStore.fromBackupJson(json);
            check(out.size() == 4, "count mismatch");
            check(out.get(0).body.equals("OTP is 123456 ✓"), "unicode body mismatch");
            check(out.get(2).body.contains("line2"), "multiline body mismatch");
            check(out.get(3).type == 3 && out.get(3).address.isEmpty(), "draft mismatch");
        });
        test("backup JSON empty list", () -> {
            List<SmsMessage> out = SmsStore.fromBackupJson(
                    SmsStore.toBackupJson(new ArrayList<>(), "Test"));
            check(out.isEmpty(), "expected empty");
        });

        // ---------- Backup JSON: negative ----------
        test("NEGATIVE malformed / wrong-format backup rejected", () -> {
            expectThrows("not JSON", () -> SmsStore.fromBackupJson(
                    "hello".getBytes(StandardCharsets.UTF_8)));
            expectThrows("wrong format", () -> SmsStore.fromBackupJson(
                    "{\"format\":\"other\",\"messages\":[]}".getBytes(StandardCharsets.UTF_8)));
            expectThrows("missing messages", () -> SmsStore.fromBackupJson(
                    "{\"format\":\"sms-vault-backup\"}".getBytes(StandardCharsets.UTF_8)));
            expectThrows("empty file", () -> SmsStore.fromBackupJson(new byte[0]));
        });
        test("NEGATIVE missing fields default safely (no crash)", () -> {
            List<SmsMessage> out = SmsStore.fromBackupJson(
                    ("{\"format\":\"sms-vault-backup\",\"messages\":[{}]}")
                            .getBytes(StandardCharsets.UTF_8));
            check(out.size() == 1 && out.get(0).body.isEmpty() && out.get(0).type == 1,
                    "defaults wrong");
        });

        // ---------- MIME: positive ----------
        test("MIME text message structure + body decodes", () -> {
            byte[] mime = GmailClient.buildTextMessage("SMS with +919999999999 (2 messages)",
                    1700000000000L, "Hello ✓\nSecond line");
            String s = new String(mime, StandardCharsets.US_ASCII);
            check(s.contains("Subject: =?UTF-8?B?"), "subject not encoded-word");
            check(s.contains("Content-Type: text/plain; charset=UTF-8"), "missing content type");
            String b64 = s.substring(s.indexOf("\r\n\r\n") + 4).replaceAll("\\s", "");
            String decoded = new String(java.util.Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
            check(decoded.equals("Hello ✓\nSecond line"), "body mismatch: " + decoded);
        });
        test("MIME attachment message: attachment bytes survive", () -> {
            byte[] attachment = new byte[5000];
            for (int i = 0; i < attachment.length; i++) attachment[i] = (byte) (i % 251);
            byte[] mime = GmailClient.buildAttachmentMessage("SMS Backup part 1/1",
                    1700000000000L, "summary", "sms-backup.json", "application/json", attachment);
            String s = new String(mime, StandardCharsets.US_ASCII);
            check(s.contains("multipart/mixed"), "not multipart");
            check(s.contains("filename=\"sms-backup.json\""), "filename missing");
            String tail = s.substring(s.indexOf("filename="));
            String b64 = tail.substring(tail.indexOf("\r\n\r\n") + 4)
                    .replaceAll("--[A-Za-z0-9_]+--", "").replaceAll("\\s", "");
            check(Arrays.equals(attachment, java.util.Base64.getDecoder().decode(b64)),
                    "attachment corrupted");
        });
        test("SHA-256 helper known vector", () -> {
            check(GmailClient.sha256Hex("abc".getBytes(StandardCharsets.UTF_8))
                    .equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"),
                    "sha256 mismatch");
        });

        // ---------- MIME: negative / injection ----------
        test("NEGATIVE header injection via subject/address is neutralised", () -> {
            String evil = "Hi\r\nBcc: victim@example.com\r\nX-Injected: 1";
            byte[] mime = GmailClient.buildTextMessage("SMS with " + evil, 1700000000000L, "body");
            String s = new String(mime, StandardCharsets.US_ASCII);
            String headers = s.substring(0, s.indexOf("\r\n\r\n"));
            check(!headers.contains("\r\nBcc:"), "Bcc header injected!");
            check(!headers.contains("X-Injected"), "custom header injected!");
            // Subject must be a single logical header (continuation lines start with space).
            for (String line : headers.split("\r\n")) {
                check(!line.startsWith("Bcc:"), "injected line present");
            }
        });
        test("NEGATIVE long unicode subject: encoded-words within RFC 2047 limit", () -> {
            StringBuilder sb = new StringBuilder("SMS with ");
            for (int i = 0; i < 60; i++) sb.append("✓éü");
            byte[] mime = GmailClient.buildTextMessage(sb.toString(), 1700000000000L, "body");
            String s = new String(mime, StandardCharsets.US_ASCII);
            String headers = s.substring(0, s.indexOf("\r\n\r\n"));
            for (String line : headers.split("\r\n")) {
                check(line.length() <= 998, "header line too long: " + line.length());
                for (String token : line.trim().split(" ")) {
                    if (token.startsWith("=?")) {
                        check(token.length() <= 75,
                                "encoded-word exceeds 75 chars: " + token.length());
                    }
                }
            }
        });
        test("NEGATIVE MIME uses CRLF line endings throughout", () -> {
            byte[] mime = GmailClient.buildAttachmentMessage("t", 1700000000000L,
                    "body text that is long enough to wrap in base64 encoding for sure, yes indeed it is",
                    "f.json", "application/json", new byte[300]);
            String s = new String(mime, StandardCharsets.US_ASCII);
            String withoutCrlf = s.replace("\r\n", "");
            check(!withoutCrlf.contains("\n"), "bare LF found in MIME message");
            check(!withoutCrlf.contains("\r"), "bare CR found in MIME message");
        });

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.out.println("FAILURES:");
            for (String f : failures) System.out.println("  " + f);
            System.exit(1);
        }
    }
}
