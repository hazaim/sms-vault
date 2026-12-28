package com.haz.smsvault;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.Telephony;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** Reads/writes the Android SMS provider and (de)serialises backup files. */
public final class SmsStore {
    private SmsStore() {}

    /**
     * Reads all SMS (inbox, sent, drafts, outbox, failed, queued), oldest first.
     * If sinceDate &gt; 0, only messages after that checkpoint are returned.
     * Note: MMS and RCS chat messages are not in this provider and cannot be read
     * by any third-party app; only SMS is backed up.
     */
    public static List<SmsMessage> readAll(Context context, long sinceDate, long sinceId) {
        return readAllLimited(context, sinceDate, sinceId, Integer.MAX_VALUE);
    }

    private static List<SmsMessage> readAllLimited(Context context, long sinceDate, long sinceId,
                                                   int limit) {
        List<SmsMessage> out = new ArrayList<>();
        String[] projection = {
                Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS,
                Telephony.Sms.DATE, Telephony.Sms.DATE_SENT, Telephony.Sms.READ,
                Telephony.Sms.TYPE, Telephony.Sms.SUBJECT, Telephony.Sms.BODY,
                Telephony.Sms.SERVICE_CENTER
        };
        String selection = null;
        String[] args = null;
        if (sinceDate > 0) {
            selection = "(date > ?) OR (date = ? AND _id > ?)";
            args = new String[]{String.valueOf(sinceDate), String.valueOf(sinceDate),
                    String.valueOf(sinceId)};
        }
        try (Cursor c = context.getContentResolver().query(
                Telephony.Sms.CONTENT_URI, projection, selection, args, "date ASC, _id ASC")) {
            if (c == null) return out;
            int iId = c.getColumnIndexOrThrow(Telephony.Sms._ID);
            int iThread = c.getColumnIndexOrThrow(Telephony.Sms.THREAD_ID);
            int iAddr = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS);
            int iDate = c.getColumnIndexOrThrow(Telephony.Sms.DATE);
            int iDateSent = c.getColumnIndexOrThrow(Telephony.Sms.DATE_SENT);
            int iRead = c.getColumnIndexOrThrow(Telephony.Sms.READ);
            int iType = c.getColumnIndexOrThrow(Telephony.Sms.TYPE);
            int iSubject = c.getColumnIndexOrThrow(Telephony.Sms.SUBJECT);
            int iBody = c.getColumnIndexOrThrow(Telephony.Sms.BODY);
            int iSc = c.getColumnIndexOrThrow(Telephony.Sms.SERVICE_CENTER);
            while (out.size() < limit && c.moveToNext()) {
                SmsMessage m = new SmsMessage();
                m.id = c.getLong(iId);
                m.threadId = c.getLong(iThread);
                m.address = nullToEmpty(c.getString(iAddr));
                m.date = c.getLong(iDate);
                m.dateSent = c.getLong(iDateSent);
                m.read = c.getInt(iRead);
                m.type = c.getInt(iType);
                m.subject = nullToEmpty(c.getString(iSubject));
                m.body = nullToEmpty(c.getString(iBody));
                m.serviceCenter = nullToEmpty(c.getString(iSc));
                out.add(m);
            }
        }
        return out;
    }

    /**
     * Reads at most {@code limit} messages after the (date, id) checkpoint,
     * oldest first. Lets large backups stream in batches instead of loading
     * every message into memory. Advance the checkpoint to the last returned
     * message and call again; an empty/short batch means the end.
     */
    public static List<SmsMessage> readBatch(Context context, long sinceDate, long sinceId,
                                             int limit) {
        List<SmsMessage> all = readAllLimited(context, sinceDate, sinceId, limit);
        return all;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** Lightweight counts for the Preview screen; streams the cursor and never
     *  loads message bodies into memory. */
    public static class Summary {
        public int messageCount;
        public int conversationCount;
        public long earliestDate;
        public long latestDate;
    }

    public static Summary readSummary(Context context, long sinceDate, long sinceId) {
        Summary summary = new Summary();
        java.util.Set<String> conversations = new java.util.HashSet<>();
        String selection = null;
        String[] args = null;
        if (sinceDate > 0) {
            selection = "(date > ?) OR (date = ? AND _id > ?)";
            args = new String[]{String.valueOf(sinceDate), String.valueOf(sinceDate),
                    String.valueOf(sinceId)};
        }
        try (Cursor c = context.getContentResolver().query(
                Telephony.Sms.CONTENT_URI,
                new String[]{Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.DATE},
                selection, args, "date ASC")) {
            if (c == null) return summary;
            while (c.moveToNext()) {
                long threadId = c.getLong(0);
                String address = nullToEmpty(c.getString(1));
                long date = c.getLong(2);
                conversations.add(threadId > 0 ? "t" + threadId : "a" + address);
                if (summary.messageCount == 0) summary.earliestDate = date;
                summary.latestDate = date;
                summary.messageCount++;
            }
        }
        summary.conversationCount = conversations.size();
        return summary;
    }

    /** Serialises messages to the versioned JSON backup format. */
    public static byte[] toBackupJson(List<SmsMessage> messages, String deviceLabel) throws Exception {
        JSONObject root = new JSONObject();
        root.put("format", "sms-vault-backup");
        root.put("version", 1);
        root.put("createdAt", isoNow());
        root.put("device", deviceLabel);
        root.put("count", messages.size());
        JSONArray arr = new JSONArray();
        for (SmsMessage m : messages) arr.put(m.toJson());
        root.put("messages", arr);
        return root.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static List<SmsMessage> fromBackupJson(byte[] data) throws Exception {
        JSONObject root = new JSONObject(new String(data, StandardCharsets.UTF_8));
        if (!"sms-vault-backup".equals(root.optString("format"))) {
            throw new IllegalArgumentException("This is not an SMS Vault backup file.");
        }
        JSONArray arr = root.getJSONArray("messages");
        List<SmsMessage> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            out.add(SmsMessage.fromJson(arr.getJSONObject(i)));
        }
        return out;
    }

    /**
     * Writes messages back into the SMS provider. Android only allows this when
     * the app is the default SMS app, so callers must arrange that first.
     * Duplicates (same address + date + body) are skipped.
     * Returns {inserted, skipped}.
     */
    static String dedupKey(String address, long date, String body) {
        return address + "\u0000" + date + "\u0000" + body;
    }

    public static int[] restore(Context context, List<SmsMessage> messages,
                                  java.util.function.IntConsumer progress) {
        // Preload existing message keys in one query instead of querying the
        // provider once per restored message.
        java.util.Set<String> existing = new java.util.HashSet<>();
        try (Cursor c = context.getContentResolver().query(
                Telephony.Sms.CONTENT_URI,
                new String[]{Telephony.Sms.ADDRESS, Telephony.Sms.DATE, Telephony.Sms.BODY},
                null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    existing.add(dedupKey(nullToEmpty(c.getString(0)), c.getLong(1),
                            nullToEmpty(c.getString(2))));
                }
            }
        } catch (Exception ignored) {
            // If preloading fails, inserts still proceed; duplicates are possible
            // but no message is lost.
        }
        int inserted = 0, skipped = 0;
        for (int i = 0; i < messages.size(); i++) {
            SmsMessage m = messages.get(i);
            if (existing.contains(dedupKey(m.address, m.date, m.body))) {
                skipped++;
            } else {
                ContentValues v = new ContentValues();
                v.put(Telephony.Sms.ADDRESS, m.address);
                v.put(Telephony.Sms.BODY, m.body);
                v.put(Telephony.Sms.DATE, m.date);
                v.put(Telephony.Sms.DATE_SENT, m.dateSent);
                v.put(Telephony.Sms.READ, m.read);
                v.put(Telephony.Sms.SEEN, 1);
                v.put(Telephony.Sms.TYPE, m.type >= 1 && m.type <= 6 ? m.type : 1);
                if (!m.subject.isEmpty()) v.put(Telephony.Sms.SUBJECT, m.subject);
                Uri uri = context.getContentResolver().insert(Telephony.Sms.CONTENT_URI, v);
                if (uri != null) {
                    inserted++;
                    existing.add(dedupKey(m.address, m.date, m.body));
                } else {
                    skipped++;
                }
            }
            if (progress != null && (i % 25 == 0 || i == messages.size() - 1)) {
                progress.accept(i + 1);
            }
        }
        return new int[]{inserted, skipped};
    }


    public static String isoNow() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    public static String formatDate(long millis) {
        if (millis <= 0) return "unknown date";
        return new SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())
                .format(new Date(millis));
    }

    public static String formatDay(long millis) {
        if (millis <= 0) return "unknown";
        return new SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(new Date(millis));
    }
}
