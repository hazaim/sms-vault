package com.haz.smsvault;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/**
 * Required component for default-SMS-handler eligibility (restore only).
 * SMS Vault never sends messages.
 */
public class HeadlessSmsSendService extends Service {
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        stopSelf(startId);
        return START_NOT_STICKY;
    }
}
