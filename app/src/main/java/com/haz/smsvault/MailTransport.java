package com.haz.smsvault;

import java.util.List;

/** How backup emails get into Gmail: OAuth API or IMAP with an app password. */
public interface MailTransport {
    List<GmailClient.Label> listLabels() throws Exception;

    /** Creates the label if needed; returns an ID/name usable for inserts. */
    String ensureLabel(String labelName) throws Exception;

    /** Inserts one MIME message under the label. Returns an ID or empty. */
    String insertMessage(byte[] mime, String labelId, long dateMillis) throws Exception;
}
