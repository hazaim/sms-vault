package com.haz.smsvault;

import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.provider.Telephony;
import android.telephony.SmsMessage;

/**
 * Receives incoming SMS only while SMS Vault is (temporarily) the default SMS
 * app during a restore, and stores them in the inbox so nothing is lost.
 */
public class SmsDeliverReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Telephony.Sms.Intents.SMS_DELIVER_ACTION.equals(intent.getAction())) return;
        SmsMessage[] parts = Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (parts == null || parts.length == 0) return;
        StringBuilder body = new StringBuilder();
        for (SmsMessage part : parts) {
            if (part.getMessageBody() != null) body.append(part.getMessageBody());
        }
        ContentValues v = new ContentValues();
        v.put(Telephony.Sms.ADDRESS, parts[0].getOriginatingAddress());
        v.put(Telephony.Sms.BODY, body.toString());
        v.put(Telephony.Sms.DATE, parts[0].getTimestampMillis());
        v.put(Telephony.Sms.READ, 0);
        v.put(Telephony.Sms.SEEN, 0);
        v.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX);
        try {
            context.getContentResolver().insert(Telephony.Sms.Inbox.CONTENT_URI, v);
        } catch (Exception ignored) {
            // Not the default app (shouldn't happen for SMS_DELIVER); nothing safe to do.
        }
    }
}
