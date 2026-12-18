package com.goroute.user;

import androidx.annotation.NonNull;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

/** FCM bildirişlərini tətbiq bağlı olanda belə qəbul edir və göstərir (notification və ya data mesajı). */
public class GoRouteMessagingService extends FirebaseMessagingService {
    @Override
    public void onMessageReceived(@NonNull RemoteMessage message) {
        Map<String, String> d = message.getData();
        RemoteMessage.Notification n = message.getNotification();
        if (n != null) {
            Notifier.show(this, n.getTitle(), n.getBody());
        } else if (d.get("title") != null || d.get("body") != null) {
            Notifier.show(this, d.get("title"), d.get("body"));
        }
    }

    @Override
    public void onNewToken(@NonNull String token) {
        // Yeni token tətbiq açılanda JS tərəfindən (initPush) yenidən qeyd olunur
    }
}
