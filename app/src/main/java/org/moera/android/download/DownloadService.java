package org.moera.android.download;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.OperationCanceledException;
import android.os.SystemClock;
import android.util.Log;
import android.webkit.URLUtil;
import androidx.annotation.MainThread;
import androidx.annotation.Nullable;
import androidx.core.app.ServiceCompat;
import org.moera.android.BuildConfig;
import org.moera.android.R;

public class DownloadService extends Service {

    public interface Listener {
        void onProgress(String name, int percent);
        void onFinished(String name, int message, @Nullable Uri uri, String mimeType);
        void onIdle();
    }

    private static final class Transfer {
        final String token = UUID.randomUUID().toString();
        final CancellationSignal cancellation = new CancellationSignal();
        final long started = SystemClock.elapsedRealtime();
        final String name;
        final String mimeType;
        final int notificationId;
        volatile int percent = -1;
        int notifiedPercent;
        boolean notified;

        Transfer(Intent intent, int startId) {
            name = intent.getStringExtra(EXTRA_NAME);
            mimeType = intent.getType();
            notificationId = 0x30000000 | (startId & 0x0fffffff);
        }
    }

    static final String CANCEL = "org.moera.android.actions.CancelDownload";
    private static final String EXTRA_URL = "url";
    private static final String EXTRA_NAME = "name";
    private static final long PROGRESS_DELAY_MS = 650;
    private static final long NOTIFICATION_DELAY_MS = 2000;
    private static final long UPDATE_INTERVAL_MS = 350;
    private static final Set<Listener> listeners = new CopyOnWriteArraySet<>();
    private static final ArrayDeque<DownloadFile.Result> pendingResults = new ArrayDeque<>();
    private static Transfer visibleTransfer;
    private static int visiblePercent = -1;

    private final Map<String, Transfer> transfers = new LinkedHashMap<>();
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable update = this::updateProgress;
    private DownloadNotifications notifications;
    private Transfer foreground;
    private boolean foregroundImmediate;
    private boolean stopping;
    private int lastStartId;

    public static void start(Context context, String url, String fileName, String mimeType) {
        String name = fileName == null || fileName.isBlank() ? URLUtil.guessFileName(url, null, mimeType) : fileName;
        Intent intent = new Intent(context, DownloadService.class)
            .putExtra(EXTRA_URL, url)
            .putExtra(EXTRA_NAME, DownloadFile.baseName(name))
            .setType(mimeType == null || mimeType.isBlank() ? "application/octet-stream" : mimeType);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (IllegalStateException | SecurityException e) {
            Log.w("DownloadService", "Could not start download service", e);
            reportFailure(context, name, mimeType);
        }
    }

    public static void reportFailure(Context context, String name, String mimeType) {
        DownloadFile.Result failure = new DownloadFile.Result(null, mimeType,
            DownloadFile.failureMessage(mimeType), DownloadFile.baseName(name));
        new Handler(Looper.getMainLooper()).post(() ->
            deliver(new DownloadNotifications(context), UUID.randomUUID().toString(), failure, false));
    }

    private static void deliver(
        DownloadNotifications notifications, String token, DownloadFile.Result result, boolean longRunning
    ) {
        if (result.message() != R.string.download_cancelled && (longRunning || listeners.isEmpty())) {
            if (!notifications.result(token, result) && listeners.isEmpty()) {
                // Notifications can be disabled. Offer Open when the user returns to the app.
                pendingResults.addLast(result);
            }
        }
        for (Listener listener : listeners) {
            listener.onFinished(result.name(), result.message(), result.uri(), result.mimeType());
        }
    }

    @MainThread
    public static void addListener(Listener listener) {
        if (!listeners.add(listener)) {
            return;
        }
        if (visibleTransfer != null) {
            listener.onProgress(visibleTransfer.name, visiblePercent);
        }
        while (!pendingResults.isEmpty()) {
            DownloadFile.Result result = pendingResults.removeFirst();
            listener.onFinished(result.name(), result.message(), result.uri(), result.mimeType());
        }
    }

    @MainThread
    public static void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    @MainThread
    static void cancelVisible() {
        if (visibleTransfer != null) {
            visibleTransfer.cancellation.cancel();
        }
    }

    public static Intent openIntent(Uri uri, String mimeType) {
        return new Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        notifications = new DownloadNotifications(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        if (intent != null && CANCEL.equals(intent.getAction())) {
            Uri data = intent.getData();
            Transfer transfer = data == null ? null : transfers.get(data.getSchemeSpecificPart());
            if (transfer != null) {
                transfer.cancellation.cancel();
            }
        } else if (intent != null && intent.hasExtra(EXTRA_URL)) {
            Transfer transfer = new Transfer(intent, startId);
            transfers.put(transfer.token, transfer);
            // Android 12+ requires immediate promotion from a user action. Defer the visible notification
            // for a quick save. Earlier versions let a service started on screen promote only if needed.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && foreground == null && !promote(transfer, false)) {
                finish(transfer, null);
                return START_NOT_STICKY;
            }
            String url = intent.getStringExtra(EXTRA_URL);
            executor.execute(() -> download(transfer, url));
            updateProgress();
        }
        if (transfers.isEmpty()) {
            stopSelfResult(startId);
        }
        return START_NOT_STICKY;
    }

    private void download(Transfer transfer, String url) {
        DownloadFile.Result saved = null;
        try {
            saved = DownloadFile.save(this, url, transfer.name, transfer.mimeType, transfer.cancellation,
                (bytes, total) -> transfer.percent = total > 0 ? (int) Math.min(100, bytes * 100.0 / total) : -1);
        } catch (OperationCanceledException ignored) {
            // A user cancellation has its own result and removes the partial file.
        } catch (IOException | RuntimeException e) {
            if (BuildConfig.DEBUG && !transfer.cancellation.isCanceled()) {
                Log.w("DownloadService", "Could not save file", e);
            }
        }
        DownloadFile.Result result = saved;
        main.post(() -> finish(transfer, result));
    }

    private void updateProgress() {
        main.removeCallbacks(update);
        if (stopping) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        Transfer latest = null;
        for (Transfer transfer : transfers.values()) {
            int percent = transfer.percent;
            long elapsed = now - transfer.started;
            if (elapsed >= PROGRESS_DELAY_MS) {
                latest = transfer;
            }
            if (elapsed >= NOTIFICATION_DELAY_MS && (!transfer.notified || transfer.notifiedPercent != percent)) {
                if (foreground == null || (foreground == transfer && !foregroundImmediate)) {
                    if (!promote(transfer, true)) {
                        return;
                    }
                    transfer.notified = notifications.enabled();
                } else {
                    Notification notification = notifications.progress(transfer.token, transfer.name, percent, true);
                    transfer.notified = notifications.post(null, transfer.notificationId, notification);
                }
                transfer.notifiedPercent = percent;
            }
        }
        showProgress(latest);
        if (!transfers.isEmpty()) {
            main.postDelayed(update, UPDATE_INTERVAL_MS);
        }
    }

    private static void showProgress(@Nullable Transfer transfer) {
        int percent = transfer == null ? -1 : transfer.percent;
        if (transfer == visibleTransfer && percent == visiblePercent) {
            return;
        }
        visibleTransfer = transfer;
        visiblePercent = percent;
        for (Listener listener : listeners) {
            if (transfer != null) {
                listener.onProgress(transfer.name, percent);
            } else {
                listener.onIdle();
            }
        }
    }

    private boolean promote(Transfer transfer, boolean immediate) {
        Notification notification = notifications.progress(transfer.token, transfer.name, transfer.percent, immediate);
        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC : 0;
        try {
            ServiceCompat.startForeground(this, transfer.notificationId, notification, type);
        } catch (IllegalStateException | SecurityException e) {
            Log.w("DownloadService", "Could not promote download service", e);
            stopping = true;
            stopSelf();
            return false;
        }
        foreground = transfer;
        foregroundImmediate = immediate;
        return true;
    }

    private void finish(Transfer transfer, @Nullable DownloadFile.Result saved) {
        if (transfers.remove(transfer.token) == null) {
            return;
        }
        if (!stopping && foreground == transfer) {
            if (transfers.isEmpty()) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                foreground = null;
            } else {
                Transfer next = transfers.values().iterator().next();
                promote(next, next.notified);
            }
        }
        if (!stopping && transfer.notified) {
            notifications.cancel(transfer.notificationId);
        }
        updateProgress();

        if (saved == null) {
            int message = !stopping && transfer.cancellation.isCanceled() ? R.string.download_cancelled
                : DownloadFile.failureMessage(transfer.mimeType);
            saved = new DownloadFile.Result(null, transfer.mimeType, message, transfer.name);
        }
        deliver(notifications, transfer.token, saved, transfer.notified);
        if (!stopping && transfers.isEmpty()) {
            stopSelfResult(lastStartId);
        }
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        // Android 15 limits how long a background data-sync service may run.
        stopping = true;
        stopSelf();
    }

    @Override
    public void onDestroy() {
        stopping = true;
        main.removeCallbacks(update);
        if (visibleTransfer != null && transfers.containsKey(visibleTransfer.token)) {
            showProgress(null);
        }
        for (Transfer transfer : transfers.values()) {
            transfer.cancellation.cancel();
            notifications.cancel(transfer.notificationId);
        }
        // Workers report their final outcome after publishing or removing the partial file.
        executor.shutdown();
        super.onDestroy();
    }
}
