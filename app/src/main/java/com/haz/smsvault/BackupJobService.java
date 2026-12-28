package com.haz.smsvault;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.SharedPreferences;

import java.util.List;

/**
 * Scheduled incremental backup to the connected mailbox (searchable emails).
 * Runs only with mailbox credentials saved; notifies on failure, and on
 * success only if the user enabled success notifications.
 */
public class BackupJobService extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            boolean ok = runBackup();
            jobFinished(params, !ok);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true; // reschedule
    }

    private boolean runBackup() {
        SharedPreferences prefs = getSharedPreferences("sms_vault", MODE_PRIVATE);
        try {
            CredentialStore store = new CredentialStore(this);
            if (!store.hasCredentials()) return true;
            long sinceDate = prefs.getLong("lastBackupDate", 0);
            long sinceId = prefs.getLong("lastBackupId", 0);
            List<SmsMessage> messages = SmsStore.readAll(this, sinceDate, sinceId);
            if (messages.isEmpty()) {
                prefs.edit().putLong("lastScheduleCheckAt", System.currentTimeMillis()).apply();
                return true;
            }
            MailTransport transport = new GmailImapClient(store.email(), store.appPassword(),
                    store.host(), store.port());
            String label = prefs.getString("label", "SMS Backup");
            String labelId = transport.ensureLabel(label);
            List<List<SmsMessage>> units = BackupPlanner.planConversationUnits(messages);
            for (List<SmsMessage> unit : units) {
                String who = unit.get(0).address.isEmpty() ? "Unknown" : unit.get(0).address;
                StringBuilder body = new StringBuilder("SMS conversation with " + who + "\n\n");
                for (SmsMessage m : unit) {
                    body.append(m.isIncoming() ? "◀ " : "▶ ")
                            .append(m.isIncoming() ? who : "Me").append(" · ")
                            .append(SmsStore.formatDate(m.date)).append("\n")
                            .append(m.body).append("\n\n");
                }
                long emailDate = unit.get(unit.size() - 1).date;
                byte[] mime = GmailClient.buildTextMessage(
                        "SMS with " + who + " (" + unit.size() + " messages)",
                        emailDate, body.toString(), who);
                transport.insertMessage(mime, labelId, emailDate);
            }
            SmsMessage last = messages.get(messages.size() - 1);
            prefs.edit().putLong("lastBackupDate", last.date)
                    .putLong("lastBackupId", last.id)
                    .putLong("lastBackupAt", System.currentTimeMillis())
                    .putString("lastBackupError", "")
                    .apply();
            if (prefs.getBoolean("notifySuccess", false)) {
                notifyUser("SMS Vault backup done",
                        messages.size() + " new SMS backed up to " + label + ".");
            }
            return true;
        } catch (Exception e) {
            prefs.edit().putString("lastBackupError", String.valueOf(e.getMessage()))
                    .putLong("lastBackupFailAt", System.currentTimeMillis()).apply();
            notifyUser("SMS Vault backup failed",
                    String.valueOf(e.getMessage()) + " Open SMS Vault to retry.");
            return false;
        }
    }

    private void notifyUser(String title, String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(
                "backup", "Backup status", NotificationManager.IMPORTANCE_DEFAULT));
        Notification n = new Notification.Builder(this, "backup")
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle(title).setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true).build();
        nm.notify(42, n);
    }
}
