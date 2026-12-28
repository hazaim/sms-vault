package com.haz.smsvault;

import org.json.JSONException;
import org.json.JSONObject;

/** One SMS row from the Android SMS provider (content://sms). */
public class SmsMessage {
    public long id;
    public long threadId;
    public String address = "";
    public long date;        // epoch millis
    public long dateSent;    // epoch millis, may be 0
    public int read;         // 0/1
    public int type;         // 1 inbox, 2 sent, 3 draft, 4 outbox, 5 failed, 6 queued
    public String subject = "";
    public String body = "";
    public String serviceCenter = "";

    public boolean isIncoming() {
        return type == 1;
    }

    public String typeName() {
        switch (type) {
            case 1: return "Inbox";
            case 2: return "Sent";
            case 3: return "Draft";
            case 4: return "Outbox";
            case 5: return "Failed";
            case 6: return "Queued";
            default: return "Type " + type;
        }
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("threadId", threadId);
        o.put("address", address);
        o.put("date", date);
        o.put("dateSent", dateSent);
        o.put("read", read);
        o.put("type", type);
        o.put("subject", subject);
        o.put("body", body);
        o.put("serviceCenter", serviceCenter);
        return o;
    }

    public static SmsMessage fromJson(JSONObject o) {
        SmsMessage m = new SmsMessage();
        m.id = o.optLong("id");
        m.threadId = o.optLong("threadId");
        m.address = o.optString("address", "");
        m.date = o.optLong("date");
        m.dateSent = o.optLong("dateSent");
        m.read = o.optInt("read", 1);
        m.type = o.optInt("type", 1);
        m.subject = o.optString("subject", "");
        m.body = o.optString("body", "");
        m.serviceCenter = o.optString("serviceCenter", "");
        return m;
    }
}
