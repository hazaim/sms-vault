package com.haz.smsvault;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Human-readable exports (HTML/CSV) and call-log formatting. Pure Java. */
public final class ExportFormats {
    private ExportFormats() {}

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String csv(String s) {
        return "\"" + s.replace("\"", "\"\"").replace("\r", " ").replace("\n", "\\n") + "\"";
    }

    private static String day(long millis) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date(millis));
    }

    public static String toHtml(List<SmsMessage> messages) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html><head><meta charset=\"utf-8\">")
          .append("<title>SMS Vault export</title><style>")
          .append("body{font-family:sans-serif;max-width:760px;margin:24px auto;padding:0 16px}")
          .append(".m{border:1px solid #ddd;border-radius:10px;padding:10px 14px;margin:8px 0}")
          .append(".in{background:#f3f6fb}.out{background:#e8f7ee;margin-left:48px}")
          .append(".meta{color:#666;font-size:13px}pre{white-space:pre-wrap;font-family:inherit}")
          .append("</style></head><body><h1>SMS export — ")
          .append(messages.size()).append(" messages</h1>");
        for (SmsMessage m : messages) {
            sb.append("<div class=\"m ").append(m.isIncoming() ? "in" : "out").append("\">")
              .append("<div class=\"meta\">").append(esc(m.address)).append(" · ")
              .append(day(m.date)).append(" · ").append(esc(m.typeName())).append("</div>")
              .append("<pre>").append(esc(m.body)).append("</pre></div>");
        }
        return sb.append("</body></html>").toString();
    }

    public static String toCsv(List<SmsMessage> messages) {
        StringBuilder sb = new StringBuilder("address,date,type,body\n");
        for (SmsMessage m : messages) {
            sb.append(csv(m.address)).append(',').append(csv(day(m.date))).append(',')
              .append(csv(m.typeName())).append(',').append(csv(m.body)).append('\n');
        }
        return sb.toString();
    }

    /** One call-log entry as a readable line. */
    public static String callLine(String number, String name, long date, long durationSec,
                                  int type) {
        String kind = type == 1 ? "Incoming" : type == 2 ? "Outgoing"
                : type == 3 ? "Missed" : type == 5 ? "Rejected" : "Call";
        String who = (name != null && !name.isEmpty()) ? name + " (" + number + ")" : number;
        return kind + " · " + who + " · " + day(date)
                + (durationSec > 0 ? " · " + durationSec + "s" : "");
    }
}
