package com.haz.smsvault;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Present so Android accepts SMS Vault as a default SMS handler during a
 * restore. MMS content is not downloaded or backed up by this app; switch your
 * default SMS app back immediately after restoring.
 */
public class MmsReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // Verify the protected broadcast action; intentionally no-op otherwise.
        // See class comment.
        if (intent == null) return;
        String action = intent.getAction();
        if (!"android.provider.Telephony.WAP_PUSH_DELIVER".equals(action)
                && !"android.intent.action.DATA_SMS_RECEIVED".equals(action)) {
            return;
        }
    }
}
