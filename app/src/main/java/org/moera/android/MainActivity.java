package org.moera.android;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.ext.SdkExtensions;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.core.app.ActivityCompat;
import androidx.core.graphics.Insets;
import androidx.core.os.BundleCompat;
import androidx.core.os.LocaleListCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.firebase.messaging.FirebaseMessaging;
import org.moera.android.download.DownloadFeedback;
import org.moera.android.js.JsInterface;
import org.moera.android.js.JsInterfaceCallback;
import org.moera.android.js.JsMessages;
import org.moera.android.media.MediaSelectionCoordinator;
import org.moera.android.media.MediaShare;
import org.moera.android.media.MediaUploadListener;
import org.moera.android.media.MediaUploadOperations;
import org.moera.android.media.SelectedMediaStore;
import org.moera.android.media.WebClientCapabilities;
import org.moera.android.media.database.MediaUploadEntity;
import org.moera.android.operations.PushRelayOperations;
import org.moera.android.operations.StoryOperations;
import org.moera.android.settings.Settings;
import org.moera.android.util.Debounced;
import org.moera.android.util.MimeUtil;
import org.moera.lib.UniversalLocation;

public class MainActivity extends AppCompatActivity {

    private static class WritePermissionCallback implements ActivityResultCallback<Boolean> {

        private final List<ActivityResultCallback<Boolean>> requests = new ArrayList<>();

        public void request(ActivityResultLauncher<String> launcher, Runnable granted, Runnable denied) {
            requests.add(isGranted -> {
                if (isGranted) {
                    granted.run();
                } else {
                    denied.run();
                }
            });
            if (requests.size() == 1) {
                launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
        }

        @Override
        public void onActivityResult(Boolean isGranted) {
            var answered = new ArrayList<>(requests);
            requests.clear();
            answered.forEach(request -> request.onActivityResult(isGranted));
        }

    }

    private static class NotificationPermissionCallback implements ActivityResultCallback<Boolean> {

        private final Context context;
        private Runnable runnable;
        private boolean pending;

        public NotificationPermissionCallback(Context context) {
            this.context = context;
        }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        public void request(ActivityResultLauncher<String> launcher, Runnable ifGranted) {
            if (ifGranted != null) {
                runnable = ifGranted;
            }
            if (!pending) {
                pending = true;
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS);
            }
        }

        @Override
        public void onActivityResult(Boolean isGranted) {
            pending = false;
            if (isGranted) {
                if (runnable != null) {
                    runnable.run();
                }
                runnable = null;
                return;
            }
            runnable = null;

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                return; // Will never be used in this situation anyway
            }

            SharedPreferences prefs = context.getSharedPreferences(Preferences.GLOBAL, MODE_PRIVATE);
            long delay = prefs.getLong(Preferences.NOTIFICATION_PERMISSION_ASK_DELAY, 0);
            delay = delay != 0 ? (delay <= 64 ? delay * 2 : delay) : 1;
            long next = Instant.now().plus(delay, ChronoUnit.DAYS).getEpochSecond();
            SharedPreferences.Editor editPrefs = prefs.edit();
            editPrefs.putLong(Preferences.NOTIFICATION_PERMISSION_ASK_DELAY, delay);
            editPrefs.putLong(Preferences.NOTIFICATION_PERMISSION_NEXT_ASK, next);
            editPrefs.apply();
        }

    }

    private static class UriCallback {

        protected ValueCallback<Uri[]> callback;
        protected JsMessages jsMessages;
        protected MediaSelectionCoordinator mediaSelectionCoordinator;
        protected boolean nativeSelection;
        protected String[] acceptTypes;

        public void configure(
            ValueCallback<Uri[]> callback,
            JsMessages jsMessages,
            MediaSelectionCoordinator mediaSelectionCoordinator,
            boolean nativeSelection,
            String[] acceptTypes
        ) {
            if (this.callback != null) {
                this.callback.onReceiveValue(null);
            }
            this.callback = callback;
            this.jsMessages = jsMessages;
            this.mediaSelectionCoordinator = mediaSelectionCoordinator;
            this.nativeSelection = nativeSelection;
            this.acceptTypes = acceptTypes != null ? acceptTypes.clone() : new String[0];
        }

        protected ValueCallback<Uri[]> takeCallback() {
            ValueCallback<Uri[]> result = callback;
            callback = null;
            return result;
        }

        public void cancel() {
            ValueCallback<Uri[]> callback = takeCallback();
            if (callback != null) {
                callback.onReceiveValue(null);
            }
        }

    }

    private static class PickFileCallback extends UriCallback implements ActivityResultCallback<Uri> {

        @Override
        public void onActivityResult(Uri uri) {
            ValueCallback<Uri[]> callback = takeCallback();
            if (callback == null) {
                return;
            }
            if (uri == null) {
                callback.onReceiveValue(null);
                return;
            }
            if (nativeSelection) {
                callback.onReceiveValue(null);
                mediaSelectionCoordinator.select(List.of(uri), acceptTypes);
                return;
            }
            if (Objects.equals(uri.getScheme(), "content")) {
                callback.onReceiveValue(null);
                jsMessages.contentSelected(List.of(uri.toString()));
            } else {
                callback.onReceiveValue(new Uri[]{uri});
            }
        }

    }

    private static class PickFilesCallback extends UriCallback implements ActivityResultCallback<List<Uri>> {

        @Override
        public void onActivityResult(List<Uri> uris) {
            ValueCallback<Uri[]> callback = takeCallback();
            if (callback == null) {
                return;
            }
            if (uris == null || uris.isEmpty()) {
                callback.onReceiveValue(null);
                return;
            }
            if (nativeSelection) {
                callback.onReceiveValue(null);
                mediaSelectionCoordinator.select(uris, acceptTypes);
                return;
            }

            List<String> contentUris = new ArrayList<>();
            List<Uri> otherUris = new ArrayList<>();
            for (Uri uri : uris) {
                if (Objects.equals(uri.getScheme(), "content")) {
                    contentUris.add(uri.toString());
                } else {
                    otherUris.add(uri);
                }
            }

            if (!contentUris.isEmpty()) {
                jsMessages.contentSelected(contentUris);
            }
            callback.onReceiveValue(otherUris.isEmpty() ? null : otherUris.toArray(new Uri[0]));
        }

    }

    private static final String TAG = MainActivity.class.getSimpleName();
    private static final String STATE_SHARE_ID = "mediaShareId";
    private static final String STATE_SHARE_HANDLED = "mediaShareHandled";
    private static final String STATE_SHARE_INTENT = "mediaShareIntent";
    private static final String STATE_SHARE_HOME = "mediaShareHome";

    private ActivityResultLauncher<String> writePermissionLauncher;
    private ActivityResultLauncher<String> notificationsPermissionLauncher;
    private ActivityResultLauncher<String[]> pickFileLauncher;
    private ActivityResultLauncher<String[]> pickFilesLauncher;
    private ActivityResultLauncher<PickVisualMediaRequest> pickImageLauncher;
    private ActivityResultLauncher<PickVisualMediaRequest> pickImagesLauncher;
    private final WritePermissionCallback writePermissionCallback = new WritePermissionCallback();
    private final NotificationPermissionCallback notificationPermissionCallback
            = new NotificationPermissionCallback(this);
    private final PickFileCallback pickFileCallback = new PickFileCallback();
    private final PickFilesCallback pickFilesCallback = new PickFilesCallback();
    private Settings settings;
    private JsMessages jsMessages;
    private WebClientCapabilities webClientCapabilities;
    private MediaSelectionCoordinator mediaSelectionCoordinator;
    private MediaUploadOperations mediaUploadOperations;
    private MediaUploadListener mediaUploadListener;
    private DownloadFeedback downloadFeedback;
    private String shareId;
    private String shareHome;
    private boolean shareHandled;
    private View fullscreenView;
    private WebChromeClient.CustomViewCallback fullscreenViewCallback;
    private int systemBarsBehavior;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (savedInstanceState != null) {
            Intent intent = BundleCompat.getParcelable(savedInstanceState, STATE_SHARE_INTENT, Intent.class);
            if (intent != null) {
                setIntent(intent);
            }
            shareId = savedInstanceState.getString(STATE_SHARE_ID);
            shareHome = savedInstanceState.getString(STATE_SHARE_HOME);
            shareHandled = savedInstanceState.getBoolean(STATE_SHARE_HANDLED);
        }
        if (!loadSettings()) {
            return;
        }
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        initLocale();
        GoogleApiAvailability.getInstance().makeGooglePlayServicesAvailable(this);
        initPermissions();
        markStoryAsRead();
        setContentView(R.layout.activity_main);
        View swipeRefresh = findViewById(R.id.swipeRefreshLayout);
        View downloadProgress = findViewById(R.id.downloadProgressPanel);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.mainLayout), (v, insets) -> {
            Insets safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
            );
            swipeRefresh.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            downloadProgress.setPadding(safe.left, safe.top, safe.right, 0);
            return insets;
        });
        downloadFeedback = new DownloadFeedback(this, this::requestTransferNotificationPermission);
        initWebView();
        openIntent();
        initConnectivityMonitor();
        initPush();
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        if (MediaShare.isShare(intent)) {
            setIntent(intent);
            shareId = null;
            shareHome = null;
            shareHandled = false;
            webClientCapabilities.reset();
            openIntent();
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        if (MediaShare.isShare(getIntent())) {
            state.putParcelable(STATE_SHARE_INTENT, MediaShare.forRecreation(getIntent(), shareHandled));
            state.putString(STATE_SHARE_ID, shareId);
            state.putString(STATE_SHARE_HOME, shareHome);
            state.putBoolean(STATE_SHARE_HANDLED, shareHandled);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (downloadFeedback != null) {
            downloadFeedback.start();
        }
    }

    @Override
    protected void onStop() {
        if (downloadFeedback != null) {
            downloadFeedback.stop();
        }
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        GoogleApiAvailability.getInstance().makeGooglePlayServicesAvailable(this);
        MainMessagingService.cancelAllNotifications(this);
        if (mediaUploadOperations != null) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                setEditorActive(true);
            }
            mediaUploadOperations.reconcileScheduledUploads();
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    @Override
    public void onTopResumedActivityChanged(boolean isTopResumedActivity) {
        super.onTopResumedActivityChanged(isTopResumedActivity);
        setEditorActive(isTopResumedActivity);
    }

    @Override
    protected void onPause() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            setEditorActive(false);
        }
        super.onPause();
    }

    private void setEditorActive(boolean active) {
        if (mediaUploadOperations == null) {
            return;
        }
        String draftId = webClientCapabilities.setEditorActive(active);
        if (active) {
            mediaUploadOperations.addListener(mediaUploadListener);
            if (draftId != null) {
                mediaUploadOperations.assignToDraft(draftId, webClientCapabilities);
            }
            if (webClientCapabilities.isNativeMediaUploadEnabled()) {
                mediaUploadOperations.requestStates();
            }
        } else {
            mediaUploadOperations.removeListener(mediaUploadListener);
        }
    }

    @Override
    protected void onDestroy() {
        hideFullscreenView();
        pickFileCallback.cancel();
        pickFilesCallback.cancel();
        if (webClientCapabilities != null) {
            webClientCapabilities.reset();
        }
        super.onDestroy();
    }

    private boolean loadSettings() {
        try {
            settings = new Settings(this);
        } catch (IOException e) {
            if (BuildConfig.DEBUG) {
                Log.e(TAG, "Cannot load settings", e);
            }
            finish();
            return false;
        }
        return true;
    }

    private void initLocale() {
        SharedPreferences prefs = getSharedPreferences(Preferences.GLOBAL, MODE_PRIVATE);
        String lang = prefs.getString(Preferences.LANG, null);
        if (lang != null) {
            LocaleListCompat appLocale = LocaleListCompat.forLanguageTags(lang);
            AppCompatDelegate.setApplicationLocales(appLocale);
        }
    }

    private void initPermissions() {
        writePermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            writePermissionCallback
        );
        notificationsPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(),
            notificationPermissionCallback
        );
        pickImageLauncher = registerForActivityResult(
            new ActivityResultContracts.PickVisualMedia(),
            pickFileCallback
        );
        pickImagesLauncher = registerForActivityResult(
            new ActivityResultContracts.PickMultipleVisualMedia(getPickImagesLimit()),
            pickFilesCallback
        );
        pickFileLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),
            pickFileCallback
        );
        pickFilesLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenMultipleDocuments(),
            pickFilesCallback
        );
    }

    private static int getPickImagesLimit() {
        int pickImagesLimit = 20;
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 2
        ) {
            pickImagesLimit = MediaStore.getPickImagesMaxLimit();
        }
        return pickImagesLimit;
    }

    private void markStoryAsRead() {
        if (getIntent().getExtras() != null) {
            String storyId = getIntent().getStringExtra(Actions.EXTRA_STORY_ID);
            if (storyId != null) {
                StoryOperations.storyMarkAsRead(this, storyId);
            }
        }
    }

    private void withNotificationsPermissions(Runnable ifGranted) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            ifGranted.run();
            return;
        }
        if (!settings.getBool("mobile.notifications.enabled")) {
            return;
        }
        if (
            ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED
        ) {
            ifGranted.run();
            return;
        }
        SharedPreferences prefs = getSharedPreferences(Preferences.GLOBAL, MODE_PRIVATE);
        Instant nextAsk = Instant.ofEpochSecond(prefs.getLong(Preferences.NOTIFICATION_PERMISSION_NEXT_ASK, 0));
        if (nextAsk.isAfter(Instant.now())) {
            return;
        }
        notificationPermissionCallback.request(notificationsPermissionLauncher, ifGranted);
    }

    private void requestTransferNotificationPermission() {
        if (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
            || ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED
        ) {
            return;
        }
        SharedPreferences prefs = getSharedPreferences(Preferences.GLOBAL, MODE_PRIVATE);
        if (prefs.getBoolean(Preferences.UPLOAD_NOTIFICATION_PERMISSION_REQUESTED, false)) {
            return;
        }
        prefs.edit().putBoolean(Preferences.UPLOAD_NOTIFICATION_PERMISSION_REQUESTED, true).apply();
        notificationPermissionCallback.request(notificationsPermissionLauncher, null);
    }

    private void registerWithFcm() {
        FirebaseMessaging.getInstance().register().addOnCompleteListener(
            registrationTask -> {
                if (!registrationTask.isSuccessful()) {
                    if (BuildConfig.DEBUG) {
                        Log.w(TAG, "FCM registration failed", registrationTask.getException());
                    }
                }
            }
        );
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void initWebView() {
        StickerWebView webView = getWebView();

        SwipeRefreshLayout swipeRefreshLayout = findViewById(R.id.swipeRefreshLayout);
        swipeRefreshLayout.setOnRefreshListener(webView::reload);

        webView.getSettings().setJavaScriptEnabled(true);
        JsInterfaceCallback jsCallback = new JsInterfaceCallback() {

            @Override
            public void requestUploadNotificationPermission() {
                runOnUiThread(MainActivity.this::requestTransferNotificationPermission);
            }

            @Override
            public void updatePushRelay() {
                runOnUiThread(
                    () -> withNotificationsPermissions(
                        MainActivity.this::registerWithFcm
                    )
                );
            }

            @Override
            public void onBack() {
                runOnUiThread(() -> {
                    if (webView.canGoBack()) {
                        webView.goBack();
                    } else {
                        finish();
                    }
                });
            }

            @Override
            public String getSharedText() {
                if (!MediaShare.isShare(getIntent())) {
                    return null;
                }
                CharSequence text = getIntent().getCharSequenceExtra(Intent.EXTRA_TEXT);
                return text != null ? text.toString() : null;
            }

            @Override
            public String getSharedTextType() {
                if (!MediaShare.isShare(getIntent())) {
                    return null;
                }
                return Objects.equals(getIntent().getType(), "text/html") ? "html" : "text";
            }

            @Override
            public void withWritePermission(Runnable granted, Runnable denied) {
                runOnUiThread(() -> writePermissionCallback.request(writePermissionLauncher, granted, denied));
            }

            @Override
            public void toast(String text) {
                runOnUiThread(
                    () -> Toast.makeText(MainActivity.this, text, Toast.LENGTH_SHORT).show()
                );
            }

            @Override
            public void setSwipeRefreshEnabled(boolean enabled) {
                runOnUiThread(
                    () -> swipeRefreshLayout.setEnabled(enabled)
                );
            }

            @Override
            public void restartStickerInput() {
                runOnUiThread(() -> getSystemService(InputMethodManager.class).restartInput(webView));
            }

            @Override
            public void changeLanguage(String lang) {
                runOnUiThread(
                    () -> {
                        LocaleListCompat appLocale = LocaleListCompat.forLanguageTags(lang);
                        AppCompatDelegate.setApplicationLocales(appLocale);
                    }
                );
            }

        };
        webClientCapabilities = new WebClientCapabilities();
        jsMessages = new JsMessages(webView, getWebClientUri(), webClientCapabilities);
        mediaUploadOperations = MediaUploadOperations.getInstance(
            this, Boolean.TRUE.equals(settings.getBool("mobile.developer"))
        );
        mediaUploadListener = new MediaUploadListener() {

            @Override
            public void onState(MediaUploadEntity upload) {
                jsMessages.mediaUploadState(upload);
            }

            @Override
            public void onProgress(MediaUploadEntity upload) {
                jsMessages.mediaUploadProgress(upload);
            }

            @Override
            public void onCompleted(MediaUploadEntity upload) {
                jsMessages.mediaUploadCompleted(upload);
            }

            @Override
            public void onFailed(MediaUploadEntity upload) {
                jsMessages.mediaUploadFailed(upload);
            }

            @Override
            public void onTransientFailure(String id, String draftId, String code, String message) {
                jsMessages.mediaUploadFailed(
                    id,
                    draftId,
                    code,
                    message,
                    false,
                    false
                );
            }

        };
        mediaUploadOperations.cleanupExpiredSelections(Instant.now().minus(1, ChronoUnit.DAYS).toEpochMilli());
        SelectedMediaStore selectedMediaStore = new SelectedMediaStore(this);
        mediaSelectionCoordinator = new MediaSelectionCoordinator(
            this, selectedMediaStore, jsMessages, webClientCapabilities
        );
        webView.setStickerInputHandler(webClientCapabilities, mediaSelectionCoordinator);
        webView.addJavascriptInterface(
            new JsInterface(
                this,
                settings,
                jsCallback,
                webClientCapabilities,
                mediaUploadOperations
            ),
            "Android"
        );
        webView.getSettings().setDomStorageEnabled(true);
        webView.getSettings().setAllowFileAccess(true);
        webView.getSettings().setAllowContentAccess(true);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setWebViewClient(new WebViewClient() {

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                webClientCapabilities.reset();
                pickFileCallback.cancel();
                pickFilesCallback.cancel();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                swipeRefreshLayout.setRefreshing(false);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request.isRedirect()) {
                    return false;
                }
                String clientHost = getWebClientUri().getHost();
                String requestHost = request.getUrl().getHost();
                if (requestHost != null && requestHost.equalsIgnoreCase(clientHost)) {
                    return false;
                }

                try {
                    CustomTabsIntent customTabsIntent = new CustomTabsIntent.Builder().build();
                    customTabsIntent.launchUrl(MainActivity.this, request.getUrl());
                } catch (Exception e) {
                    Toast
                        .makeText(MainActivity.this, getString(R.string.url_no_handler), Toast.LENGTH_SHORT)
                        .show();
                }

                return true;
            }

        });
        webView.setWebChromeClient(new WebChromeClient() {

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                showFullscreenView(view, callback);
            }

            @Override
            public void onHideCustomView() {
                hideFullscreenView();
            }

            @Override
            public boolean onShowFileChooser(
                WebView webView, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams
            ) {
                boolean multi = fileChooserParams.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE;
                String[] acceptTypes = fileChooserParams.getAcceptTypes();

                var callback = multi ? pickFilesCallback : pickFileCallback;
                callback.configure(
                    filePathCallback,
                    jsMessages,
                    mediaSelectionCoordinator,
                    webClientCapabilities.isNativeMediaUploadEnabled(),
                    acceptTypes
                );

                try {
                    ActivityResultContracts.PickVisualMedia.VisualMediaType visualMediaType = null;
                    if (MimeUtil.isImagesOnly(acceptTypes)) {
                        visualMediaType = ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE;
                    } else if (MimeUtil.isVideosOnly(acceptTypes)) {
                        visualMediaType = ActivityResultContracts.PickVisualMedia.VideoOnly.INSTANCE;
                    } else if (MimeUtil.isImagesAndVideosOnly(acceptTypes)) {
                        visualMediaType = ActivityResultContracts.PickVisualMedia.ImageAndVideo.INSTANCE;
                    }
                    if (visualMediaType != null) {
                        var launcher = multi ? pickImagesLauncher : pickImageLauncher;
                        launcher.launch(
                            new PickVisualMediaRequest.Builder()
                                .setMediaType(visualMediaType)
                                .build()
                        );
                    } else {
                        var launcher = multi ? pickFilesLauncher : pickFileLauncher;
                        launcher.launch(MimeUtil.acceptedMimeTypes(acceptTypes));
                    }
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(MainActivity.this, getString(R.string.url_no_handler), Toast.LENGTH_SHORT).show();
                    callback.cancel();
                }

                return true;
            }

        });

        getOnBackPressedDispatcher().addCallback(new OnBackPressedCallback(true) {

            @Override
            public void handleOnBackPressed() {
                if (shareId != null && !shareHandled) {
                    finish();
                    return;
                }
                if (fullscreenView != null) {
                    hideFullscreenView();
                    return;
                }
                jsMessages.back();
            }

        });
    }

    private void openIntent() {
        String url = getWebViewUrl();
        MediaShare share = MediaShare.from(getIntent());
        if (share == null || shareHandled) {
            getWebView().loadUrl(url);
            return;
        }

        SharedPreferences prefs = getSharedPreferences(Preferences.GLOBAL, MODE_PRIVATE);
        String home = prefs.getString(Preferences.HOME_LOCATION, null);
        String token = prefs.getString(Preferences.HOME_TOKEN, null);
        if (
            home == null || home.isBlank()
            || token == null || token.isBlank()
            || shareHome != null && !shareHome.equals(home)
        ) {
            shareHandled = true;
            Toast.makeText(this, R.string.media_share_connect, Toast.LENGTH_LONG).show();
            getWebView().loadUrl(url);
            return;
        }

        if (shareId == null) {
            shareId = UUID.randomUUID().toString();
            shareHome = home;
        }
        String pendingId = shareId;
        SwipeRefreshLayout refresh = findViewById(R.id.swipeRefreshLayout);
        refresh.setRefreshing(true);
        mediaUploadOperations.startShared(share, pendingId, home, queued -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || !pendingId.equals(shareId)) {
                return;
            }
            shareHandled = true;
            if (queued == 0 || queued < share.uris().size()) {
                Toast.makeText(this, R.string.media_share_failed, Toast.LENGTH_LONG).show();
            }
            getWebView().loadUrl(url);
            if (queued > 0) {
                requestTransferNotificationPermission();
            }
        }));
    }

    private void showFullscreenView(View view, WebChromeClient.CustomViewCallback callback) {
        if (fullscreenView != null) {
            callback.onCustomViewHidden();
            return;
        }

        fullscreenView = view;
        fullscreenViewCallback = callback;

        FrameLayout container = findViewById(R.id.fullscreenContainer);
        container.addView(
            view,
            new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        );
        findViewById(R.id.swipeRefreshLayout).setVisibility(View.GONE);
        container.setVisibility(View.VISIBLE);

        WindowInsetsControllerCompat insetsController = WindowCompat.getInsetsController(getWindow(), container);
        systemBarsBehavior = insetsController.getSystemBarsBehavior();
        insetsController.setSystemBarsBehavior(
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        );
        insetsController.hide(WindowInsetsCompat.Type.systemBars());
    }

    private void hideFullscreenView() {
        if (fullscreenView == null) {
            return;
        }

        View view = fullscreenView;
        WebChromeClient.CustomViewCallback callback = fullscreenViewCallback;
        fullscreenView = null;
        fullscreenViewCallback = null;

        FrameLayout container = findViewById(R.id.fullscreenContainer);
        container.removeView(view);
        container.setVisibility(View.GONE);
        findViewById(R.id.swipeRefreshLayout).setVisibility(View.VISIBLE);

        WindowInsetsControllerCompat insetsController = WindowCompat.getInsetsController(getWindow(), container);
        insetsController.setSystemBarsBehavior(systemBarsBehavior);
        insetsController.show(WindowInsetsCompat.Type.systemBars());

        callback.onCustomViewHidden();
    }

    private String getWebViewUrl() {
        SharedPreferences prefs = getSharedPreferences(Preferences.GLOBAL, MODE_PRIVATE);

        String webViewUrl;

        final String webClientUrl = getString(R.string.web_client_url);
        final String webClientDevUrl = getString(R.string.web_client_dev_url);

        if (Objects.equals(getIntent().getAction(), Intent.ACTION_VIEW) && getIntent().getData() != null) {
            Uri.Builder builder = getWebClientUri().buildUpon();
            Uri intentUri = getIntent().getData();
            webViewUrl = builder
                .encodedPath(intentUri.getEncodedPath())
                .encodedQuery(intentUri.getEncodedQuery())
                .build()
                .toString();
        } else if (MediaShare.isShare(getIntent())) {
            Uri homeUri = Uri.parse(prefs.getString(Preferences.HOME_LOCATION, ""));
            String homeOwnerName = prefs.getString(Preferences.HOME_OWNER_NAME, null);
            UniversalLocation uni = new UniversalLocation(
                homeOwnerName, homeUri.getScheme(), homeUri.getAuthority(), "/compose", null, null
            );
            webViewUrl = getWebClientUri().buildUpon()
                .encodedPath(uni.toString())
                .build()
                .toString();
        } else if (getIntent().getData() != null) {
            webViewUrl = getIntent().getData().toString();
        } else if (getIntent().getExtras() != null && getIntent().getExtras().containsKey("url")) {
            webViewUrl = getIntent().getExtras().getString("url", "");
        } else {
            webViewUrl = prefs.getString(Preferences.CURRENT_URL, webClientUrl);
        }

        if (settings.getBool("mobile.developer")) {
            webViewUrl = webViewUrl.replace(webClientUrl, webClientDevUrl);
        } else {
            webViewUrl = webViewUrl.replace(webClientDevUrl, webClientUrl);
        }

        return webViewUrl;
    }

    private void initConnectivityMonitor() {
        try {
            ConnectivityManager connectivityManager = getSystemService(ConnectivityManager.class);
            connectivityManager.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {

                private final Debounced networkChanged = new Debounced(
                    () -> runOnUiThread(jsMessages::networkChanged),
                    2000
                );

                @Override
                public void onLinkPropertiesChanged(@NonNull Network network, @NonNull LinkProperties linkProperties) {
                    networkChanged.execute();
                }

            });
        } catch (Exception e) {
            if (BuildConfig.DEBUG) {
                Log.e(TAG, "Cannot register ConnectivityManager callback", e);
            }
        }
    }

    private void initPush() {
        MainMessagingService.cancelAllNotifications(this);
        MainMessagingService.createNotificationChannel(this);
        PushRelayOperations.refresh(this);
    }

    private Uri getWebClientUri() {
        boolean developer = settings.getBool("mobile.developer");
        return Uri.parse(getString(developer ? R.string.web_client_dev_url : R.string.web_client_url));
    }

    private StickerWebView getWebView() {
        return findViewById(R.id.webView);
    }

}
