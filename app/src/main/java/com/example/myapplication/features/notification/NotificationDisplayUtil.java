package com.example.myapplication.features.notification;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.example.myapplication.R;
import com.example.myapplication.core.MyApplication;
import com.example.myapplication.features.chat.ChatRoomActivity;

public final class NotificationDisplayUtil {

    private NotificationDisplayUtil() {
    }

    /** Android 13+ phải xin quyền lúc chạy, nếu không sẽ không hiện thông báo nào. */
    public static void requestPermissionIfNeeded(Activity activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity,
                    new String[] { Manifest.permission.POST_NOTIFICATIONS }, 1001);
        }
    }

    public static void showChatNotification(Context context, String title, String body,
            @Nullable String conversationId) {
        if (context == null) {
            return;
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        String safeTitle = title == null || title.trim().isEmpty()
                ? context.getString(R.string.notification_center_title)
                : title.trim();
        String safeBody = body == null ? "" : body;

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, MyApplication.CHAT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(safeTitle)
                .setContentText(safeBody)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(safeBody))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true);

        int notificationId = (int) System.currentTimeMillis();
        if (conversationId != null && !conversationId.trim().isEmpty()) {
            // Một thông báo cho mỗi cuộc trò chuyện; bấm vào mở đúng phòng chat.
            notificationId = conversationId.hashCode();
            Intent intent = new Intent(context, ChatRoomActivity.class)
                    .putExtra(ChatRoomActivity.EXTRA_CONVERSATION_ID, conversationId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            builder.setContentIntent(PendingIntent.getActivity(context, notificationId, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        }

        NotificationManagerCompat manager = NotificationManagerCompat.from(context);
        manager.notify(notificationId, builder.build());
    }
}
