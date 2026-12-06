package org.moera.android.download;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import androidx.annotation.Nullable;
import org.moera.android.MainActivity;
import org.moera.android.R;

final class DownloadNotifications {

    private static final String CHANNEL_ID = "org.moera.Downloads";
    private static final int INTENT_FLAGS = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;

    private final Context context;
    private final NotificationManager manager;

    DownloadNotifications(Context context) {
        this.context = context;
        manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
            CHANNEL_ID, context.getString(R.string.download_channel_name), NotificationManager.IMPORTANCE_LOW
        ));
    }

    Notification progress(String token, String name, int percent, boolean visible) {
        Intent cancel = new Intent(context, DownloadService.class)
            .setAction(DownloadService.CANCEL)
            .setData(Uri.fromParts("moera-download", token, null));
        Notification.Action cancelAction = new Notification.Action.Builder(
            null, context.getString(android.R.string.cancel), PendingIntent.getService(context, 0, cancel, INTENT_FLAGS)
        ).build();
        Notification.Builder builder = new Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(context.getString(R.string.download_saving, name))
            .setContentIntent(returnToApp())
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, Math.max(0, percent), percent < 0)
            .addAction(cancelAction);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(visible
                ? Notification.FOREGROUND_SERVICE_IMMEDIATE : Notification.FOREGROUND_SERVICE_DEFERRED);
        }
        return builder.build();
    }

    boolean result(String token, DownloadFile.Result saved) {
        PendingIntent open = saved.uri() != null
            ? PendingIntent.getActivity(context, 0, DownloadService.openIntent(saved.uri(), saved.mimeType()), INTENT_FLAGS)
            : returnToApp();
        Notification result = new Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(context.getString(saved.message()))
            .setContentText(saved.name())
            .setContentIntent(open)
            .setAutoCancel(true)
            .build();
        // A finished file keeps its own Open action after the service stops or starts another download.
        return post(token, 0, result);
    }

    boolean enabled() {
        return manager.areNotificationsEnabled()
            && manager.getNotificationChannel(CHANNEL_ID).getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    boolean post(@Nullable String tag, int id, Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        if (enabled()) {
            manager.notify(tag, id, notification);
            return true;
        }
        return false;
    }

    void cancel(int notificationId) {
        manager.cancel(notificationId);
    }

    private PendingIntent returnToApp() {
        Intent intent = new Intent(context, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(context, 0, intent, INTENT_FLAGS);
    }
}
