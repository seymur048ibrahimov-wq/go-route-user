package com.goroute.user;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

public class Notifier {
    public static final String CHANNEL_GENERAL = "goroute_general";

    public static void ensureChannels(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL_GENERAL) == null) {
            NotificationChannel g = new NotificationChannel(CHANNEL_GENERAL, "Bildirişlər", NotificationManager.IMPORTANCE_HIGH);
            g.setDescription("Sifariş vəziyyəti, endirimlər və mesajlar");
            g.enableVibration(true);
            g.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(g);
        }
    }

    public static void show(Context c, String title, String body) {
        ensureChannels(c);
        String t = (title != null && !title.isEmpty()) ? title : "Go Route";
        String b = body != null ? body : "";
        NotificationCompat.Builder nb = new NotificationCompat.Builder(c, CHANNEL_GENERAL)
                .setSmallIcon(R.drawable.ic_stat_goroute)
                .setContentTitle(t)
                .setContentText(b)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(b))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setContentIntent(PendingIntent.getActivity(c, 1,
                        new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        try {
            NotificationManagerCompat.from(c).notify((int) (System.currentTimeMillis() & 0x7fffffff), nb.build());
        } catch (SecurityException ignored) { }
    }
}
