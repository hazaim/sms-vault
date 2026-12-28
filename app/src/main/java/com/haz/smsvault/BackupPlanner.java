package com.haz.smsvault;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure planning logic for backups (no Android dependencies, unit-testable):
 * label validation, chunking into Gmail-sized parts, conversation grouping,
 * and the incremental-backup checkpoint predicate.
 */
public final class BackupPlanner {
    public static final int MAX_MESSAGES_PER_FILE_PART = 3000;
    public static final long MAX_BYTES_PER_FILE_PART = 3_000_000;
    public static final int MAX_MESSAGES_PER_CONVERSATION_EMAIL = 200;
    public static final long MAX_BYTES_PER_CONVERSATION_EMAIL = 2_000_000;

    private BackupPlanner() {}

    /** Returns an error message if the Gmail label name is invalid, else null. */
    public static String validateLabel(String label) {
        if (label == null || label.trim().isEmpty()) {
            return "Type a Gmail label name first, e.g. SMS Backup.";
        }
        String[] reserved = {"INBOX", "SENT", "DRAFT", "DRAFTS", "TRASH", "SPAM",
                "STARRED", "IMPORTANT", "UNREAD", "CHAT", "MUTED"};
        for (String r : reserved) {
            if (label.equalsIgnoreCase(r)) {
                return "\"" + label + "\" is a reserved Gmail system label. "
                        + "Choose a different name, e.g. SMS Backup.";
            }
        }
        if (label.length() > 225) return "Label name is too long (max 225 characters).";
        if (label.startsWith("/") || label.endsWith("/") || label.contains("//")) {
            return "Label name cannot start or end with \"/\" or contain \"//\". "
                    + "Use e.g. Backup/SMS for a nested label.";
        }
        if (label.contains("\\")) return "Label name cannot contain a backslash.";
        return null;
    }

    public static String conversationKey(SmsMessage m) {
        return m.threadId > 0 ? "t" + m.threadId : "a" + m.address;
    }

    /** Incremental predicate: strictly after the (date, id) checkpoint. */
    public static boolean isAfterCheckpoint(SmsMessage m, long checkpointDate, long checkpointId) {
        return m.date > checkpointDate || (m.date == checkpointDate && m.id > checkpointId);
    }

    public static long estimatedBytes(SmsMessage m) {
        return m.body.getBytes(StandardCharsets.UTF_8).length
                + m.address.getBytes(StandardCharsets.UTF_8).length + 200;
    }

    /**
     * Chronological parts for backup-file mode. Input must be sorted oldest
     * first; parts preserve order so the checkpoint can advance safely per part.
     * A single message larger than the byte limit forms its own part.
     */
    public static List<List<SmsMessage>> planFileParts(List<SmsMessage> messages) {
        List<List<SmsMessage>> parts = new ArrayList<>();
        List<SmsMessage> current = new ArrayList<>();
        long currentBytes = 0;
        for (SmsMessage m : messages) {
            long size = estimatedBytes(m);
            if (!current.isEmpty() && (current.size() >= MAX_MESSAGES_PER_FILE_PART
                    || currentBytes + size > MAX_BYTES_PER_FILE_PART)) {
                parts.add(current);
                current = new ArrayList<>();
                currentBytes = 0;
            }
            current.add(m);
            currentBytes += size;
        }
        if (!current.isEmpty()) parts.add(current);
        return parts;
    }

    /**
     * One unit per conversation email, split by count and size, ordered by
     * each unit's last message date (oldest conversation first).
     */
    public static List<List<SmsMessage>> planConversationUnits(List<SmsMessage> messages) {
        Map<String, List<SmsMessage>> byConversation = new LinkedHashMap<>();
        for (SmsMessage m : messages) {
            byConversation.computeIfAbsent(conversationKey(m), k -> new ArrayList<>()).add(m);
        }
        List<List<SmsMessage>> units = new ArrayList<>();
        for (List<SmsMessage> conversation : byConversation.values()) {
            List<SmsMessage> unit = new ArrayList<>();
            long unitBytes = 0;
            for (SmsMessage m : conversation) {
                long size = estimatedBytes(m);
                if (!unit.isEmpty() && (unit.size() >= MAX_MESSAGES_PER_CONVERSATION_EMAIL
                        || unitBytes + size > MAX_BYTES_PER_CONVERSATION_EMAIL)) {
                    units.add(unit);
                    unit = new ArrayList<>();
                    unitBytes = 0;
                }
                unit.add(m);
                unitBytes += size;
            }
            if (!unit.isEmpty()) units.add(unit);
        }
        units.sort(Comparator.comparingLong(u -> u.get(u.size() - 1).date));
        return units;
    }
}
