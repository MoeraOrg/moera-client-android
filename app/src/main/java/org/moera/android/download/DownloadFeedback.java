package org.moera.android.download;

import java.text.NumberFormat;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.net.Uri;
import android.text.BidiFormatter;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import org.moera.android.R;

public class DownloadFeedback implements DownloadService.Listener {

    private record Result(String name, @StringRes int message, @Nullable Uri uri, String mimeType) {}

    private final Activity activity;
    private final View root;
    private final View progressPanel;
    private final TextView progressName;
    private final TextView progressPercent;
    private final LinearProgressIndicator progressBar;
    private final Runnable requestNotificationPermission;
    private final Deque<Result> results = new ArrayDeque<>();
    private Snackbar currentSnackbar;
    private boolean started;

    public DownloadFeedback(Activity activity, Runnable requestNotificationPermission) {
        this.activity = activity;
        this.requestNotificationPermission = requestNotificationPermission;
        root = activity.findViewById(R.id.mainLayout);
        progressPanel = root.findViewById(R.id.downloadProgressPanel);
        progressName = root.findViewById(R.id.downloadProgressName);
        progressPercent = root.findViewById(R.id.downloadProgressPercent);
        progressBar = root.findViewById(R.id.downloadProgressBar);
        root.findViewById(R.id.downloadCancel).setOnClickListener(v -> DownloadService.cancelVisible());
    }

    public void start() {
        started = true;
        DownloadService.addListener(this);
        showNextResult();
    }

    public void stop() {
        started = false;
        DownloadService.removeListener(this);
        onIdle();
        if (currentSnackbar != null) {
            currentSnackbar.dismiss();
            currentSnackbar = null;
        }
    }

    @Override
    public void onProgress(String name, int percent) {
        Locale locale = activity.getResources().getConfiguration().getLocales().get(0);
        String fileName = BidiFormatter.getInstance(locale).unicodeWrap(name);
        String label = activity.getString(R.string.download_saving, fileName);
        if (!TextUtils.equals(progressName.getText(), label)) {
            progressName.setText(label);
        }
        progressBar.setIndeterminate(percent < 0);
        progressPercent.setVisibility(percent < 0 ? View.GONE : View.VISIBLE);
        if (percent >= 0) {
            progressBar.setProgressCompat(percent, false);
            progressPercent.setText(NumberFormat.getPercentInstance(locale).format(percent / 100d));
        }
        if (progressPanel.getVisibility() != View.VISIBLE) {
            progressPanel.setVisibility(View.VISIBLE);
            requestNotificationPermission.run();
        }
    }

    @Override
    public void onIdle() {
        progressPanel.setVisibility(View.GONE);
    }

    @Override
    public void onFinished(String name, @StringRes int message, @Nullable Uri uri, String mimeType) {
        results.addLast(new Result(name, message, uri, mimeType));
        showNextResult();
    }

    private void showNextResult() {
        if (!started || currentSnackbar != null || results.isEmpty()) {
            return;
        }
        Result result = results.getFirst();
        CharSequence text = activity.getText(result.message());
        if (!TextUtils.isEmpty(result.name())) {
            text = TextUtils.concat(text, "\n", result.name());
        }
        Snackbar snackbar = Snackbar.make(root, text, Snackbar.LENGTH_LONG).setTextMaxLines(3);
        if (result.uri() != null) {
            snackbar.setAction(R.string.download_open, v -> open(result));
        }
        snackbar.addCallback(new Snackbar.Callback() {

            @Override
            public void onDismissed(@NonNull Snackbar bar, int event) {
                if (bar != currentSnackbar) {
                    return;
                }
                if (results.peekFirst() == result) {
                    results.removeFirst();
                }
                currentSnackbar = null;
                showNextResult();
            }

        });
        currentSnackbar = snackbar;
        snackbar.show();
    }

    private void open(Result result) {
        if (results.peekFirst() != result) {
            return;
        }
        // Starting a viewer can stop the Activity before the Snackbar's dismissal animation finishes.
        results.removeFirst();
        try {
            activity.startActivity(DownloadService.openIntent(result.uri(), result.mimeType()));
        } catch (ActivityNotFoundException | SecurityException e) {
            results.addFirst(new Result(result.name(), R.string.download_open_failure, null, result.mimeType()));
        }
    }

}
