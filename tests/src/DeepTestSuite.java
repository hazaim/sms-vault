package com.haz.smsvault;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Deep tests: backup planning boundaries, Gmail API client against a local
 * mock server (success, retry, auth failure, malformed responses, offline),
 * and randomised fuzz round-trips. Run via tests/run-tests.sh.
 */
public class DeepTestSuite {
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

    private static SmsMessage msg(long id, long thread, String addr, String body, long date) {
        SmsMessage m = new SmsMessage();
        m.id = id; m.threadId = thread; m.address = addr; m.body = body;
        m.type = 1; m.date = date; m.read = 1;
        return m;
    }

    private static List<SmsMessage> many(int n, int bodyLen) {
        List<SmsMessage> out = new ArrayList<>();
        char[] chars = new char[bodyLen];
        Arrays.fill(chars, 'x');
        for (int i = 0; i < n; i++) {
            out.add(msg(i + 1, 1, "+1000", new String(chars), 1700000000000L + i * 1000));
        }
        return out;
    }

    // ---- Mock Gmail server ----
    private static class MockGmail {
        final HttpServer server;
        final List<String> requests = new CopyOnWriteArrayList<>();
        final List<String> bodies = new CopyOnWriteArrayList<>();
        final List<String> authHeaders = new CopyOnWriteArrayList<>();
        volatile java.util.function.Function<String, Object[]> responder;

        MockGmail() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String req = exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath();
                requests.add(req);
                authHeaders.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                Object[] resp = responder.apply(req);
                int code = (Integer) resp[0];
                byte[] payload = ((String) resp[1]).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(code, payload.length);
                try (OutputStream os = exchange.getResponseBody()) { os.write(payload); }
            });
            server.start();
        }

        String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/gmail/v1/users/me";
        }

        void stop() { server.stop(0); }
    }

    public static void main(String[] args) throws Exception {
        // ---------- Planner: label validation ----------
        test("planner label validation (valid + nested)", () -> {
            check(BackupPlanner.validateLabel("SMS Backup") == null, "valid rejected");
            check(BackupPlanner.validateLabel("Backup/SMS") == null, "nested rejected");
            check(BackupPlanner.validateLabel("a".repeat(225)) == null, "225 rejected");
        });
        test("NEGATIVE planner label validation (reserved/empty/bad)", () -> {
            check(BackupPlanner.validateLabel("") != null, "empty accepted");
            check(BackupPlanner.validateLabel(null) != null, "null accepted");
            check(BackupPlanner.validateLabel("INBOX") != null, "INBOX accepted");
            check(BackupPlanner.validateLabel("trash") != null, "trash accepted");
            check(BackupPlanner.validateLabel("/SMS") != null, "leading slash accepted");
            check(BackupPlanner.validateLabel("SMS/") != null, "trailing slash accepted");
            check(BackupPlanner.validateLabel("a//b") != null, "double slash accepted");
            check(BackupPlanner.validateLabel("a\\b") != null, "backslash accepted");
            check(BackupPlanner.validateLabel("a".repeat(226)) != null, "226 accepted");
        });

        // ---------- Planner: chunking ----------
        test("planner file parts: empty / exact / overflow by count", () -> {
            check(BackupPlanner.planFileParts(new ArrayList<>()).isEmpty(), "empty not empty");
            check(BackupPlanner.planFileParts(many(3000, 10)).size() == 1, "3000 not 1 part");
            List<List<SmsMessage>> parts = BackupPlanner.planFileParts(many(3001, 10));
            check(parts.size() == 2 && parts.get(1).size() == 1, "3001 split wrong");
            // Order preserved, nothing lost or duplicated
            int total = 0; long lastId = 0;
            for (List<SmsMessage> part : parts) for (SmsMessage m : part) {
                total++; check(m.id == lastId + 1, "order broken"); lastId = m.id;
            }
            check(total == 3001, "messages lost");
        });
        test("planner file parts: split by byte size, huge single message alone", () -> {
            List<List<SmsMessage>> parts = BackupPlanner.planFileParts(many(10, 500_000));
            check(parts.size() >= 2, "byte split did not happen");
            for (List<SmsMessage> part : parts) {
                long bytes = 0;
                for (SmsMessage m : part) bytes += BackupPlanner.estimatedBytes(m);
                check(bytes <= BackupPlanner.MAX_BYTES_PER_FILE_PART + 600_000,
                        "part too big: " + bytes);
            }
            List<SmsMessage> huge = many(1, 5_000_000);
            check(BackupPlanner.planFileParts(huge).size() == 1, "huge single lost");
        });
        test("planner conversation units: grouping, 200 split, ordering", () -> {
            List<SmsMessage> msgs = new ArrayList<>();
            msgs.addAll(many(201, 10)); // thread 1
            msgs.add(msg(999, 2, "+2000", "hi", 1600000000000L)); // older conversation
            msgs.add(msg(1000, 0, "+3000", "no thread", 1800000000000L));
            List<List<SmsMessage>> units = BackupPlanner.planConversationUnits(msgs);
            check(units.size() == 4, "expected 4 units, got " + units.size());
            check(units.get(0).get(0).address.equals("+2000"), "oldest conversation not first");
            int total = 0;
            for (List<SmsMessage> u : units) {
                total += u.size();
                check(u.size() <= 200, "unit over 200");
            }
            check(total == 203, "messages lost: " + total);
        });
        test("planner checkpoint predicate boundaries", () -> {
            SmsMessage m = msg(5, 1, "+1", "x", 1000);
            check(!BackupPlanner.isAfterCheckpoint(m, 1000, 5), "same point included");
            check(BackupPlanner.isAfterCheckpoint(m, 1000, 4), "same date higher id excluded");
            check(!BackupPlanner.isAfterCheckpoint(m, 1000, 6), "same date lower id included");
            check(BackupPlanner.isAfterCheckpoint(m, 999, 99999), "later date excluded");
            check(!BackupPlanner.isAfterCheckpoint(m, 1001, 0), "earlier date included");
        });

        // ---------- Gmail client vs mock server ----------
        MockGmail mock = new MockGmail();
        try {
            test("gmail listLabels parses user + system labels, sends auth header", () -> {
                mock.requests.clear();
                mock.responder = req -> new Object[]{200,
                        "{\"labels\":[{\"id\":\"INBOX\",\"name\":\"INBOX\",\"type\":\"system\"},"
                        + "{\"id\":\"Label_1\",\"name\":\"SMS Backup\",\"type\":\"user\"}]}"};
                List<GmailClient.Label> labels = new GmailClient("tok123", mock.base()).listLabels();
                check(labels.size() == 2 && labels.get(1).id.equals("Label_1"), "labels wrong");
                check(mock.authHeaders.get(mock.authHeaders.size() - 1).equals("Bearer tok123"),
                        "auth header missing");
            });
            test("gmail ensureLabel returns existing without creating", () -> {
                mock.requests.clear();
                mock.responder = req -> new Object[]{200,
                        "{\"labels\":[{\"id\":\"Label_9\",\"name\":\"SMS Backup\",\"type\":\"user\"}]}"};
                String id = new GmailClient("t", mock.base()).ensureLabel("sms backup");
                check(id.equals("Label_9"), "wrong id " + id);
                check(mock.requests.stream().noneMatch(r -> r.startsWith("POST")), "created duplicate");
            });
            test("gmail ensureLabel creates nested parent first", () -> {
                mock.requests.clear(); mock.bodies.clear();
                final int[] lists = {0};
                mock.responder = req -> {
                    if (req.startsWith("GET")) {
                        lists[0]++;
                        return new Object[]{200, "{\"labels\":[]}"};
                    }
                    return new Object[]{200, "{\"id\":\"Label_new\"}"};
                };
                new GmailClient("t", mock.base()).ensureLabel("Backup/SMS");
                List<String> posts = new ArrayList<>();
                for (int i = 0; i < mock.requests.size(); i++) {
                    if (mock.requests.get(i).startsWith("POST")) posts.add(mock.bodies.get(i));
                }
                check(posts.size() == 2, "expected 2 creates, got " + posts.size());
                check(posts.get(0).contains("\"Backup\""), "parent not created first: " + posts.get(0));
                check(posts.get(1).contains("Backup/SMS"), "child not created second");
            });
            test("gmail insert success: payload has label + decodable raw", () -> {
                mock.requests.clear(); mock.bodies.clear();
                mock.responder = req -> new Object[]{200, "{\"id\":\"msg1\"}"};
                byte[] mime = GmailClient.buildTextMessage("subj", 1700000000000L, "hello body");
                String id = new GmailClient("t", mock.base()).insertMessage(mime, "Label_1", 1700000000000L);
                check(id.equals("msg1"), "id wrong");
                JSONObject sent = new JSONObject(mock.bodies.get(0));
                JSONArray labelIds = sent.getJSONArray("labelIds");
                check(labelIds.getString(0).equals("Label_1"), "label missing");
                byte[] raw = java.util.Base64.getUrlDecoder().decode(sent.getString("raw"));
                check(new String(raw, StandardCharsets.US_ASCII).contains("Subject:"), "raw not MIME");
            });
            test("NEGATIVE gmail insert retries on 429 then succeeds", () -> {
                mock.requests.clear();
                final int[] calls = {0};
                mock.responder = req -> (++calls[0] == 1)
                        ? new Object[]{429, "{\"error\":{\"message\":\"rate\"}}"}
                        : new Object[]{200, "{\"id\":\"msg2\"}"};
                String id = new GmailClient("t", mock.base()).insertMessage(
                        GmailClient.buildTextMessage("s", 1L, "b"), "L", 1L);
                check(id.equals("msg2") && calls[0] == 2, "retry failed calls=" + calls[0]);
            });
            test("NEGATIVE gmail insert 401 fails fast, no retry, clear message", () -> {
                mock.requests.clear();
                mock.responder = req -> new Object[]{401, "{\"error\":{\"message\":\"bad token\"}}"};
                try {
                    new GmailClient("t", mock.base()).insertMessage(
                            GmailClient.buildTextMessage("s", 1L, "b"), "L", 1L);
                    throw new AssertionError("401 accepted");
                } catch (GmailClient.GmailException e) {
                    check(e.httpCode == 401, "code wrong");
                    check(e.getMessage().contains("Connect Gmail"), "message unclear: " + e.getMessage());
                }
                check(mock.requests.size() == 1, "401 was retried");
            });
            test("NEGATIVE gmail 403 explains API/consent setup", () -> {
                mock.responder = req -> new Object[]{403, "{\"error\":{\"message\":\"forbidden\"}}"};
                try {
                    new GmailClient("t", mock.base()).listLabels();
                    throw new AssertionError("403 accepted");
                } catch (GmailClient.GmailException e) {
                    check(e.getMessage().contains("Gmail API is enabled"), "message unclear");
                }
            });
            test("NEGATIVE gmail malformed JSON response rejected", () -> {
                mock.responder = req -> new Object[]{200, "this is not json"};
                try {
                    new GmailClient("t", mock.base()).listLabels();
                    throw new AssertionError("malformed accepted");
                } catch (Exception expected) {
                    check(expected.getMessage() == null || !expected.getMessage().contains("malformed accepted"), "wrong failure");
                }
            });
        } finally {
            mock.stop();
        }
        test("NEGATIVE gmail offline: friendly network error, not a crash", () -> {
            try {
                new GmailClient("t", "http://127.0.0.1:9/gmail/v1/users/me").listLabels();
                throw new AssertionError("offline accepted");
            } catch (GmailClient.GmailException e) {
                check(e.httpCode == 0 && e.getMessage().contains("Network problem"),
                        "unfriendly: " + e.getMessage());
            }
        });

        // ---------- Fuzz ----------
        test("fuzz: 50 random crypto round-trips + bit-flip rejection", () -> {
            Random rnd = new Random(42);
            for (int i = 0; i < 50; i++) {
                byte[] plain = new byte[rnd.nextInt(5000)];
                rnd.nextBytes(plain);
                char[] pass = ("pass-" + rnd.nextInt(100000)).toCharArray();
                byte[] enc = CryptoUtil.encrypt(plain, pass);
                check(Arrays.equals(plain, CryptoUtil.decrypt(enc, pass)), "fuzz mismatch " + i);
                if (i % 20 == 0 && enc.length > 40) {
                    byte[] tampered = enc.clone();
                    tampered[20 + rnd.nextInt(enc.length - 20)] ^= 0x40;
                    boolean rejected = false;
                    try { CryptoUtil.decrypt(tampered, pass); }
                    catch (Exception e) { rejected = true; }
                    check(rejected, "tampered fuzz accepted " + i);
                }
            }
        });
        test("fuzz: 500 random messages JSON round-trip (control chars, emoji)", () -> {
            Random rnd = new Random(7);
            int[] alphabet = "abcXYZ012 \n\r\t\"\\✓é😀\u0001\u001f".codePoints().toArray();
            List<SmsMessage> in = new ArrayList<>();
            for (int i = 0; i < 500; i++) {
                StringBuilder body = new StringBuilder();
                int len = rnd.nextInt(300);
                for (int j = 0; j < len; j++) {
                    body.appendCodePoint(alphabet[rnd.nextInt(alphabet.length)]);
                }
                in.add(msg(i, rnd.nextInt(5), "+91" + rnd.nextInt(100000),
                        body.toString(), 1700000000000L + i));
            }
            List<SmsMessage> out = SmsStore.fromBackupJson(SmsStore.toBackupJson(in, "Fuzz"));
            check(out.size() == in.size(), "count mismatch");
            for (int i = 0; i < in.size(); i++) {
                check(out.get(i).body.equals(in.get(i).body), "body mismatch at " + i);
                check(out.get(i).address.equals(in.get(i).address), "address mismatch at " + i);
            }
        });
        test("restore dedup key distinguishes address/date/body", () -> {
            String a = SmsStore.dedupKey("+1", 100, "hi");
            check(!a.equals(SmsStore.dedupKey("+2", 100, "hi")), "address ignored");
            check(!a.equals(SmsStore.dedupKey("+1", 101, "hi")), "date ignored");
            check(!a.equals(SmsStore.dedupKey("+1", 100, "bye")), "body ignored");
            check(a.equals(SmsStore.dedupKey("+1", 100, "hi")), "same key differs");
        });

        test("crypto streaming round-trip + cross-compatible with byte format", () -> {
            byte[] plain = new byte[200_000];
            new Random(3).nextBytes(plain);
            java.io.ByteArrayOutputStream encOut = new java.io.ByteArrayOutputStream();
            CryptoUtil.encryptStream(new java.io.ByteArrayInputStream(plain), encOut,
                    "stream passphrase".toCharArray());
            byte[] enc = encOut.toByteArray();
            check(CryptoUtil.isEncrypted(enc), "stream header wrong");
            // Byte-format decryptor reads stream output, and vice versa.
            check(Arrays.equals(plain, CryptoUtil.decrypt(enc, "stream passphrase".toCharArray())),
                    "stream->bytes mismatch");
            java.io.ByteArrayOutputStream decOut = new java.io.ByteArrayOutputStream();
            CryptoUtil.decryptStream(new java.io.ByteArrayInputStream(enc), decOut,
                    "stream passphrase".toCharArray());
            check(Arrays.equals(plain, decOut.toByteArray()), "stream round-trip mismatch");
            byte[] enc2 = CryptoUtil.encrypt(plain, "stream passphrase".toCharArray());
            java.io.ByteArrayOutputStream dec2 = new java.io.ByteArrayOutputStream();
            CryptoUtil.decryptStream(new java.io.ByteArrayInputStream(enc2), dec2,
                    "stream passphrase".toCharArray());
            check(Arrays.equals(plain, dec2.toByteArray()), "bytes->stream mismatch");
        });
        test("NEGATIVE crypto streaming wrong passphrase / truncated rejected", () -> {
            java.io.ByteArrayOutputStream encOut = new java.io.ByteArrayOutputStream();
            CryptoUtil.encryptStream(new java.io.ByteArrayInputStream(
                    "hello streaming world".getBytes(StandardCharsets.UTF_8)), encOut,
                    "right passphrase".toCharArray());
            byte[] enc = encOut.toByteArray();
            boolean rejected = false;
            try {
                CryptoUtil.decryptStream(new java.io.ByteArrayInputStream(enc),
                        new java.io.ByteArrayOutputStream(), "wrong passphrase".toCharArray());
            } catch (Exception e) { rejected = true; }
            check(rejected, "stream wrong passphrase accepted");
            rejected = false;
            try {
                CryptoUtil.decryptStream(new java.io.ByteArrayInputStream(
                        Arrays.copyOf(enc, 20)),
                        new java.io.ByteArrayOutputStream(), "right passphrase".toCharArray());
            } catch (Exception e) { rejected = true; }
            check(rejected, "stream truncated accepted");
        });


        // ---------- Gmail IMAP client vs mock server ----------
        test("imap login/list/create/append against mock server", () -> {
            MockImap mockImap = new MockImap(false);
            try {
                GmailImapClient client = new GmailImapClient(
                        "user@gmail.com", "abcdabcdabcdabcd", "127.0.0.1", mockImap.port(), false);
                List<GmailClient.Label> labels = client.listLabels();
                check(labels.stream().anyMatch(l -> l.name.equals("SMS Backup")),
                        "label list wrong: " + labels.size());
                check(labels.stream().noneMatch(l -> l.name.startsWith("[Gmail]")),
                        "system folders not filtered");
                String label = client.ensureLabel("Backup/SMS");
                check(label.equals("Backup/SMS"), "ensureLabel wrong");
                byte[] mime = GmailClient.buildTextMessage("subj", 1700000000000L, "hello imap");
                client.insertMessage(mime, "Backup/SMS", 1700000000000L);
                Thread.sleep(300);
                check(mockImap.commands.stream().anyMatch(c -> c.contains("LOGIN")),
                        "no LOGIN seen");
                check(mockImap.commands.stream().anyMatch(c -> c.contains("CREATE \"Backup\"")),
                        "parent label not created: " + mockImap.commands);
                check(mockImap.commands.stream().anyMatch(c -> c.contains("CREATE \"Backup/SMS\"")),
                        "child label not created");
                check(mockImap.appended.toString(StandardCharsets.US_ASCII).contains("hello imap")
                                || mockImap.appended.toString(StandardCharsets.US_ASCII)
                                        .contains(java.util.Base64.getEncoder()
                                                .encodeToString("hello imap".getBytes(
                                                        StandardCharsets.UTF_8)).substring(0, 8)),
                        "appended MIME not captured");
            } finally {
                mockImap.stop();
            }
        });
        test("NEGATIVE imap wrong app password gives friendly error", () -> {
            MockImap mockImap = new MockImap(true);
            try {
                GmailImapClient client = new GmailImapClient(
                        "user@gmail.com", "wrongwrongwrong1", "127.0.0.1", mockImap.port(), false);
                try {
                    client.listLabels();
                    throw new AssertionError("bad password accepted");
                } catch (java.io.IOException e) {
                    check(e.getMessage().contains("app password"),
                            "unfriendly: " + e.getMessage());
                }
            } finally {
                mockImap.stop();
            }
        });
        test("imap mailbox modified UTF-7 encoding", () -> {
            check(GmailImapClient.encodeMailbox("SMS Backup").equals("SMS Backup"), "ascii changed");
            check(GmailImapClient.encodeMailbox("A&B").equals("A&-B"), "ampersand wrong");
            check(GmailImapClient.encodeMailbox("Backup/SMS").equals("Backup/SMS"), "slash changed");
            check(GmailImapClient.encodeMailbox("caf\u00e9").startsWith("caf&"),
                    "unicode not encoded");
        });


        test("imap insert reconnects and retries after connection abort", () -> {
            MockImap mockImap = new MockImap(false, true);
            try {
                GmailImapClient client = new GmailImapClient(
                        "user@gmail.com", "abcdabcdabcdabcd", "127.0.0.1", mockImap.port(), false);
                byte[] mime = GmailClient.buildTextMessage("retry", 1700000000000L, "after abort");
                client.insertMessage(mime, "SMS Backup", 1700000000000L);
                Thread.sleep(300);
                check(mockImap.abortedOnce, "mock never aborted");
                check(mockImap.appended.toString(StandardCharsets.US_ASCII).contains("Subject:"),
                        "retry append not captured");
            } finally {
                mockImap.stop();
            }
        });


        test("conversation email From shows actual SMS sender, injection-safe", () -> {
            byte[] mime = GmailClient.buildTextMessage("SMS with 56321", 1700000000000L,
                    "body", "56321");
            String text = new String(mime, StandardCharsets.US_ASCII);
            check(text.contains("From: 56321 <sms-vault@localhost>"),
                    "sender not in From: " + text.substring(0, 120));
            byte[] evil = GmailClient.buildTextMessage("x", 1L, "b",
                    "Evil\r\nBcc: victim@example.com");
            String evilText = new String(evil, StandardCharsets.US_ASCII);
            check(!evilText.contains("\r\nBcc:"), "header injection via sender name");
        });


        test("mailbox providers have correct IMAP hosts", () -> {
            check("imap.mail.yahoo.com".equals(MailProvider.byId("yahoo").host), "yahoo host");
            check("outlook.office365.com".equals(MailProvider.byId("outlook").host), "outlook host");
            check("imap.mail.me.com".equals(MailProvider.byId("icloud").host), "icloud host");
            check(MailProvider.byId("custom").host.isEmpty(), "custom host blank for manual entry");
            check(MailProvider.byId("nope") == MailProvider.ALL[0], "unknown falls back to gmail");
            for (MailProvider mp : MailProvider.ALL) check(mp.port == 993, mp.id + " port");
        });


        test("html/csv export escapes content, call line formats", () -> {
            SmsMessage one = new SmsMessage();
            one.address = "56321"; one.date = 1700000000000L; one.type = 1;
            one.body = "<script>alert(1)</script> \"quoted\"";
            java.util.List<SmsMessage> msgs = java.util.Arrays.asList(one);
            String html = ExportFormats.toHtml(msgs);
            check(!html.contains("<script>alert"), "html not escaped");
            check(html.contains("&lt;script&gt;"), "escaped html missing");
            String csv = ExportFormats.toCsv(msgs);
            check(csv.startsWith("address,date,type,body"), "csv header");
            check(csv.contains("\"\"quoted\"\""), "csv quote doubling: " + csv);
            check(ExportFormats.callLine("999", "Amma", 1700000000000L, 65, 1)
                    .contains("Incoming · Amma (999)"), "call line");
        });

        test("crypto v2 header + deterministic message-id", () -> {
            byte[] enc = CryptoUtil.encrypt("hello".getBytes(StandardCharsets.UTF_8),
                    "pass1234".toCharArray());
            check(new String(enc, 0, 5, StandardCharsets.US_ASCII).equals("SMSV2"), "v2 magic");
            check("hello".equals(new String(CryptoUtil.decrypt(enc, "pass1234".toCharArray()),
                    StandardCharsets.UTF_8)), "v2 round trip");
            byte[] a = GmailClient.buildTextMessage("SMS with 56321", 1L, "body", "56321");
            byte[] b = GmailClient.buildTextMessage("SMS with 56321", 1L, "body", "56321");
            check(new String(a, StandardCharsets.US_ASCII).contains("Message-ID: <smsvault-"),
                    "message-id present");
            check(java.util.Arrays.equals(a, b), "deterministic mime");
        });


        test("NEGATIVE crypto v2 corrupt iteration count rejected", () -> {
            byte[] enc = CryptoUtil.encrypt("x".getBytes(StandardCharsets.UTF_8),
                    "pass1234".toCharArray());
            enc[5] = 0x7F; // absurd iteration count
            boolean rejected = false;
            try { CryptoUtil.decrypt(enc, "pass1234".toCharArray()); }
            catch (Exception e) { rejected = true; }
            check(rejected, "corrupt iterations accepted");
        });

        test("NEGATIVE exports handle empty + hostile input", () -> {
            check(ExportFormats.toHtml(java.util.Collections.emptyList())
                    .contains("0 messages"), "empty html");
            check(ExportFormats.toCsv(java.util.Collections.emptyList())
                    .startsWith("address,"), "empty csv");
            SmsMessage m = new SmsMessage();
            m.address = "\"><img src=x onerror=alert(1)>"; m.body = "=2+5+cmd|' /C calc'!A0";
            m.date = 1L; m.type = 1;
            String html = ExportFormats.toHtml(java.util.Arrays.asList(m));
            check(!html.contains("<img src=x"), "address XSS not escaped");
            check(ExportFormats.callLine(null, null, 0, 0, 99).contains("Call"),
                    "call line null-safe");
        });

        test("message-id differs when body differs (dedupe correctness)", () -> {
            String a = new String(GmailClient.buildTextMessage("s", 1L, "one", "56321"),
                    StandardCharsets.US_ASCII);
            String b = new String(GmailClient.buildTextMessage("s", 1L, "two", "56321"),
                    StandardCharsets.US_ASCII);
            check(!a.equals(b), "different bodies produced identical mime");
            check(a.contains("From: 56321"), "sender from");
        });

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.out.println("FAILURES:");
            for (String f : failures) System.out.println("  " + f);
            System.exit(1);
        }
    }

    /** Minimal mock IMAP server: greeting, LOGIN, LIST, CREATE, APPEND, LOGOUT. */
    private static class MockImap {
        final java.net.ServerSocket server;
        final List<String> commands = new CopyOnWriteArrayList<>();
        final java.io.ByteArrayOutputStream appended = new java.io.ByteArrayOutputStream();
        final Thread thread;
        volatile boolean running = true;
        final boolean abortFirstAppend;
        volatile boolean abortedOnce = false;

        MockImap(boolean rejectLogin) throws Exception { this(rejectLogin, false); }

        MockImap(boolean rejectLogin, boolean abortFirstAppend) throws Exception {
            this.abortFirstAppend = abortFirstAppend;
            server = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
            thread = new Thread(() -> {
                while (running) {
                    try (java.net.Socket socket = server.accept()) {
                        handle(socket, rejectLogin);
                    } catch (Exception e) {
                        if (running) { /* next connection */ }
                    }
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        int port() { return server.getLocalPort(); }

        void stop() {
            running = false;
            try { server.close(); } catch (Exception ignored) {}
        }

        private void handle(java.net.Socket socket, boolean rejectLogin) throws Exception {
            java.io.BufferedReader in = new java.io.BufferedReader(
                    new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            java.io.BufferedWriter out = new java.io.BufferedWriter(
                    new java.io.OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            out.write("* OK Mock IMAP ready\r\n"); out.flush();
            String line;
            while ((line = in.readLine()) != null) {
                commands.add(line);
                String tag = line.split(" ")[0];
                String upper = line.toUpperCase(java.util.Locale.US);
                if (upper.contains(" LOGIN ")) {
                    out.write(tag + (rejectLogin
                            ? " NO [AUTHENTICATIONFAILED] Invalid credentials\r\n"
                            : " OK LOGIN completed\r\n"));
                } else if (upper.contains(" LIST ")) {
                    out.write("* LIST (\\HasNoChildren) \"/\" \"INBOX\"\r\n");
                    out.write("* LIST (\\HasNoChildren) \"/\" \"[Gmail]/All Mail\"\r\n");
                    out.write("* LIST (\\HasNoChildren) \"/\" \"SMS Backup\"\r\n");
                    out.write(tag + " OK LIST completed\r\n");
                } else if (upper.contains(" CREATE ")) {
                    out.write(tag + " OK CREATE completed\r\n");
                } else if (upper.contains(" APPEND ")) {
                    if (abortFirstAppend && !abortedOnce) {
                        abortedOnce = true;
                        socket.close();
                        return;
                    }
                    int brace = line.lastIndexOf('{');
                    int len = Integer.parseInt(line.substring(brace + 1, line.length() - 1));
                    out.write("+ Ready for literal\r\n"); out.flush();
                    char[] buf = new char[len];
                    int read = 0;
                    while (read < len) {
                        int n = in.read(buf, read, len - read);
                        if (n < 0) break;
                        read += n;
                    }
                    appended.write(new String(buf, 0, read).getBytes(StandardCharsets.US_ASCII));
                    in.readLine(); // trailing CRLF
                    out.write(tag + " OK APPEND completed\r\n");
                } else if (upper.contains(" LOGOUT")) {
                    out.write("* BYE\r\n" + tag + " OK LOGOUT completed\r\n");
                    out.flush();
                    return;
                } else {
                    out.write(tag + " OK\r\n");
                }
                out.flush();
            }
        }
    }
}
