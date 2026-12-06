package org.moera.android.js;

import static android.content.Context.MODE_PRIVATE;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import androidx.core.app.ActivityCompat;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.moera.android.BuildConfig;
import org.moera.android.Preferences;
import org.moera.android.R;
import org.moera.android.download.DownloadService;
import org.moera.android.media.MediaUploadOperations;
import org.moera.android.media.WebClientCapabilities;
import org.moera.android.settings.Settings;
import org.moera.android.util.MimeUtil;
import org.json.JSONException;

public class JsInterface {

    private static final String TAG = JsInterface.class.getSimpleName();
    private static final String APP_FLAVOR_GOOGLE_PLAY = "google-play";
    private static final String APP_FLAVOR_APK = "apk";
    private static final int API_VERSION = 4;

    private final Context context;
    private final Settings settings;
    private final JsInterfaceCallback callback;
    private final WebClientCapabilities webClientCapabilities;
    private final MediaUploadOperations mediaUploadOperations;

    public JsInterface(
        Context context,
        Settings settings,
        JsInterfaceCallback callback,
        WebClientCapabilities webClientCapabilities,
        MediaUploadOperations mediaUploadOperations
    ) {
        this.context = context;
        this.settings = settings;
        this.callback = callback;
        this.webClientCapabilities = webClientCapabilities;
        this.mediaUploadOperations = mediaUploadOperations;
    }

    @JavascriptInterface
    public void locationChanged(String url, String location) {
        SharedPreferences.Editor prefs = context.getSharedPreferences(Preferences.GLOBAL, MODE_PRIVATE).edit();
        prefs.putString(Preferences.CURRENT_URL, url);
        prefs.apply();
    }

    @JavascriptInterface
    public void connectedToHome(String url, String token, String ownerName) {
        SharedPreferences prefs = context.getSharedPreferences(Preferences.GLOBAL, MODE_PRIVATE);

        String prevUrl = prefs.getString(Preferences.HOME_LOCATION, null);
        String prevToken = prefs.getString(Preferences.HOME_TOKEN, null);
        String prevOwnerName = prefs.getString(Preferences.HOME_OWNER_NAME, null);

        if (
            !Objects.equals(url, prevUrl)
            || !Objects.equals(token, prevToken)
            || !Objects.equals(ownerName, prevOwnerName)
        ) {
            SharedPreferences.Editor editor = prefs.edit();
            editor.putString(Preferences.HOME_LOCATION, url);
            editor.putString(Preferences.HOME_TOKEN, token);
            editor.putString(Preferences.HOME_OWNER_NAME, ownerName);
            editor.apply();
        }

        callback.updatePushRelay();
    }

    @JavascriptInterface
    public String loadSettingsMeta() {
        try {
            return IOUtils.toString(context.getResources().openRawResource(R.raw.settings), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "[]";
        }
    }

    @JavascriptInterface
    public String loadSettings() {
        return settings.toString();
    }

    @JavascriptInterface
    public void storeSettings(String data) {
        settings.update(data);
    }

    @JavascriptInterface
    public void share(String url, String title) {
        String text = StringUtils.isEmpty(title) ? url : title + " " + url;

        Intent sendIntent = new Intent()
            .setAction(Intent.ACTION_SEND)
            .putExtra(Intent.EXTRA_TEXT, text)
            .setType("text/plain");

        context.startActivity(Intent.createChooser(sendIntent, context.getString(R.string.share_to)));
    }

    @JavascriptInterface
    public void saveImage(String url, String mimeType) {
        // The gallery also calls this bridge method for videos.
        String fileName = MimeUtil.isImageType(mimeType)
            ? UUID.randomUUID() + "." + getImageExtension(url)
            : URLUtil.guessFileName(url, null, MimeUtil.toMediaStoreMimeType(mimeType));
        saveFile(url, fileName, mimeType);
    }

    @JavascriptInterface
    public void saveFile(String url, String fileName, String mimeType) {
        Runnable start = () -> DownloadService.start(context, url, fileName, mimeType);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
            || ActivityCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED) {
            start.run();
        } else if (callback != null) {
            callback.withWritePermission(start, () -> DownloadService.reportFailure(context, fileName, mimeType));
        }
    }

    private String getImageExtension(String url) {
        String path = Uri.parse(url).getPath();
        if (path != null) {
            int pos = path.lastIndexOf(".");
            if (pos >= 0 && pos < path.length() - 1) {
                return path.substring(pos + 1);
            }
        }
        return "jpg";
    }

    @JavascriptInterface
    public String getSharedText() {
        return callback != null ? callback.getSharedText() : null;
    }

    @JavascriptInterface
    public String getSharedTextType() {
        return callback != null ? callback.getSharedTextType() : null;
    }

    @JavascriptInterface
    public void back() {
        if (callback != null) {
            callback.onBack();
        }
    }

    @JavascriptInterface
    public void toast(String text) {
        if (callback != null) {
            callback.toast(text);
        }
    }

    @JavascriptInterface
    public void setSwipeRefreshEnabled(boolean enabled) {
        if (callback != null) {
            callback.setSwipeRefreshEnabled(enabled);
        }
    }

    @JavascriptInterface
    public String getFlavor() {
        return APP_FLAVOR_GOOGLE_PLAY;
    }

    @JavascriptInterface
    public int getApiVersion() {
        return API_VERSION;
    }

    @JavascriptInterface
    public void setWebClientCapabilities(String json) {
        try {
            webClientCapabilities.set(json);
        } catch (JSONException e) {
            webClientCapabilities.reset();
        }
    }

    @JavascriptInterface
    public void setStickerInput(String editorId, String accept) {
        if (webClientCapabilities.setStickerInput(editorId, accept)) {
            callback.restartStickerInput();
        }
    }

    @JavascriptInterface
    public void startMediaUpload(String id, boolean downsize, String draftId) {
        if (webClientCapabilities.isNativeMediaUploadEnabled()) {
            mediaUploadOperations.start(
                id,
                downsize,
                draftId,
                webClientCapabilities.getClientId(),
                callback::requestUploadNotificationPermission
            );
        }
    }

    @JavascriptInterface
    public void assignMediaUploadsToDraft(String draftId) {
        if (webClientCapabilities.isNativeMediaUploadEnabled()) {
            mediaUploadOperations.assignToDraft(draftId, webClientCapabilities);
        }
    }

    @JavascriptInterface
    public void assignMediaUploadToDraft(String id, String draftId) {
        mediaUploadOperations.assignToDraft(id, draftId, webClientCapabilities);
    }

    @JavascriptInterface
    public void cancelMediaUpload(String id) {
        mediaUploadOperations.cancel(id);
    }

    @JavascriptInterface
    public void discardSelectedMedia(String id) {
        mediaUploadOperations.discardSelected(id);
    }

    @JavascriptInterface
    public void requestMediaUploadStates() {
        if (webClientCapabilities.isNativeMediaUploadEnabled()) {
            mediaUploadOperations.requestStates();
        }
    }

    @JavascriptInterface
    public void acknowledgeMediaUpload(String id) {
        mediaUploadOperations.acknowledge(id);
    }

    @JavascriptInterface
    public void abandonDraft(String draftId) {
        mediaUploadOperations.abandonDraft(draftId);
    }

    @JavascriptInterface
    public void log(String text) {
        Log.i(TAG, text);
    }

    @JavascriptInterface
    public String getContentUriMimeType(String uriString) {
        try {
            return context.getContentResolver().getType(Uri.parse(uriString));
        } catch (Exception e) {
            return null;
        }
    }

    @JavascriptInterface
    public String getContentUriFileName(String uriString) {
        try {
            Uri uri = Uri.parse(uriString);
            try (
                Cursor cursor = context.getContentResolver().query(
                    uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null
                )
            ) {
                if (cursor != null && cursor.moveToFirst()) {
                    int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    if (nameIndex != -1) {
                        return cursor.getString(nameIndex);
                    }
                }
            }
        } catch (Exception e) {
            // ignore
        }
        return null;
    }

    @JavascriptInterface
    public String readContentUri(String uriString) {
        try {
            Uri uri = Uri.parse(uriString);
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    return null;
                }
                byte[] bytes = IOUtils.toByteArray(in);
                return Base64.encodeToString(bytes, Base64.NO_WRAP);
            }
        } catch (Exception e) {
            if (BuildConfig.DEBUG) {
                Log.e(TAG, "readContentUri() failed", e);
            }
            return null;
        }
    }

    @JavascriptInterface
    public void changeLanguage(String lang) {
        SharedPreferences.Editor prefsEditor = context.getSharedPreferences(Preferences.GLOBAL, MODE_PRIVATE).edit();
        prefsEditor.putString(Preferences.LANG, lang);
        prefsEditor.apply();

        callback.changeLanguage(lang);
        callback.updatePushRelay();
    }

}
