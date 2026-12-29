package com.mo3id.app;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;

/** تنبيهات البرنامج: تُجدول من الصفحة وتظهر حتى لو كان البرنامج مغلقاً، وتُعاد جدولتها بعد إعادة تشغيل الهاتف */
public class ReminderReceiver extends BroadcastReceiver {
    static final String CH = "mo3id_rem";

    @Override
    public void onReceive(Context c, Intent in) {
        String a = in.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || "android.intent.action.MY_PACKAGE_REPLACED".equals(a)) {
            schedule(c, c.getSharedPreferences("mo3id", Context.MODE_PRIVATE).getString("reminders", "[]"));
            return;
        }
        show(c, in.getIntExtra("nid", 1), in.getStringExtra("title"), in.getStringExtra("body"));
    }

    static void show(Context c, int id, String title, String body) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH, "تذكيرات المعلم", NotificationManager.IMPORTANCE_DEFAULT);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(c, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        android.app.Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new android.app.Notification.Builder(c, CH) : new android.app.Notification.Builder(c);
        b.setSmallIcon(c.getApplicationInfo().icon).setContentTitle(title == null ? "مُعِدّ الدروس" : title)
         .setContentText(body == null ? "" : body).setStyle(new android.app.Notification.BigTextStyle().bigText(body == null ? "" : body))
         .setAutoCancel(true).setContentIntent(pi);
        try { nm.notify(id, b.build()); } catch (Exception e) { }
    }

    static PendingIntent pend(Context c, int i, String title, String body) {
        Intent it = new Intent(c, ReminderReceiver.class);
        it.setAction("com.mo3id.app.REM" + i);
        it.putExtra("nid", 1000 + i); it.putExtra("title", title); it.putExtra("body", body);
        return PendingIntent.getBroadcast(c, i, it, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** يلغي التنبيهات القديمة ويجدول القائمة الجديدة (حد أقصى ٤٠) */
    static void schedule(Context c, String json) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        SharedPreferences sp = c.getSharedPreferences("mo3id", Context.MODE_PRIVATE);
        int old = sp.getInt("remCount", 0);
        for (int i = 0; i < Math.max(old, 40); i++) am.cancel(pend(c, i, "", ""));
        int n = 0;
        try {
            JSONArray arr = new JSONArray(json == null ? "[]" : json);
            long now = System.currentTimeMillis();
            for (int i = 0; i < arr.length() && n < 40; i++) {
                JSONObject o = arr.getJSONObject(i);
                long at = o.optLong("at", 0);
                if (at <= now) continue;
                PendingIntent p = pend(c, n, o.optString("title"), o.optString("body"));
                if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, p);
                else am.set(AlarmManager.RTC_WAKEUP, at, p);
                n++;
            }
        } catch (Exception e) { }
        sp.edit().putString("reminders", json == null ? "[]" : json).putInt("remCount", n).apply();
    }
}
