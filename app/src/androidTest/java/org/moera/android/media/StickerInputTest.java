package org.moera.android.media;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import android.content.ClipDescription;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputContentInfo;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import okio.Buffer;
import org.apache.commons.io.IOUtils;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.moera.android.MainActivity;
import org.moera.android.Preferences;
import org.moera.android.R;
import org.moera.android.media.api.ContentUriRequestBody;
import org.moera.android.media.database.MediaDatabase;
import org.moera.android.media.database.MediaUploadDao;
import org.moera.android.media.database.MediaUploadEntity;
import org.moera.android.settings.Settings;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
public class StickerInputTest {

    private static final String[] POST_TYPES = {"image/png", "image/gif", "image/webp"};
    // Two different frames make flattening an animated sticker observable in the uploaded bytes.
    private static final String GIF = "R0lGODlhAgACAIEAAP8AAP8AAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQBCgAB"
        + "ACwAAAAAAgACAAAIBgADABgYEAAh+QQBCgABACwAAAAAAgACAIEAAP8AAAAAAAAAAAAIBgABCAQQEAA7";
    private static final String WEBP = "UklGRooAAABXRUJQVlA4WAoAAAASAAAAAQAAAQAAQU5JTQYAAAAAAAAAAABBTk1GLgAA"
        + "AAAAAAAAAAEAAAEAAGQAAAJWUDhMFQAAAC8BQAAQDxDzH/MfDIUAAqCgieh/NABBTk1GKAAAAAAAAAAAAAEAAAEAAGQAAABW"
        + "UDhMDwAAAC8BQAAABxDR//4HIqL/AQA=";

    private static final String PAGE = """
        <textarea id="post" data-types="image/png,image/gif,image/webp"></textarea>
        <div id="comment" contenteditable="true" data-types="image/gif"></div><input id="search">
        <script>
        for (const editor of document.querySelectorAll('[data-types]')) {
            editor.onfocus = () => Android.setStickerInput(editor.id, editor.dataset.types);
            editor.onblur = () => Android.setStickerInput(editor.id, '');
        }
        window.onmessage = event => {
            const message = JSON.parse(event.data);
            if (message.stickerEditorId || ['media-selected', 'media-selection-failed'].includes(message.action)
                    || (message.action === 'media-upload-state' && message.id === window.testUploadId)) {
                StickerTest.receive(event.data);
            }
        };
        </script>
        """;

    private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private final List<Uri> originals = new ArrayList<>();
    private final List<String> selections = new ArrayList<>();
    private final Context context = ApplicationProvider.getApplicationContext();
    private final ContentResolver resolver = context.getContentResolver();
    private ActivityScenario<MainActivity> scenario;

    @Before
    public void openEditor() throws Exception {
        boolean developer = new Settings(context).getBool("mobile.developer");
        String url = context.getString(developer ? R.string.web_client_dev_url : R.string.web_client_url)
            + "/sticker-test";
        CountDownLatch loaded = new CountDownLatch(1);
        scenario = ActivityScenario.launch(new Intent(context, MainActivity.class).setData(Uri.parse("about:blank")));
        scenario.onActivity(activity -> {
            WebView view = activity.findViewById(R.id.webView);
            view.addJavascriptInterface(this, "StickerTest");
            view.requestFocus();
            WebViewClient client = view.getWebViewClient();
            view.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageStarted(WebView webView, String url, Bitmap favicon) {
                    client.onPageStarted(webView, url, favicon);
                }

                @Override
                public void onPageFinished(WebView webView, String location) {
                    client.onPageFinished(webView, location);
                    if (url.equals(location)) {
                        webView.setWebViewClient(client);
                        webView.evaluateJavascript(
                            "Android.setWebClientCapabilities('{\"nativeMediaUpload\":2,\"clientId\":\"test-document\"}')",
                            ignored -> loaded.countDown());
                    }
                }
            });
            view.loadDataWithBaseURL(url, PAGE, "text/html", "UTF-8", null);
        });
        assertTrue("Editor page loaded", loaded.await(15, TimeUnit.SECONDS));
    }

    @JavascriptInterface
    public void receive(String message) {
        messages.add(message);
    }

    @After
    public void cleanUp() {
        if (scenario != null) {
            scenario.close();
        }
        selections.forEach(new SelectedMediaStore(context)::discard);
        originals.forEach(uri -> resolver.delete(uri, null, null));
    }

    @Test
    public void committedStickersKeepTheirOriginalBytesAfterTheKeyboardUriExpires() throws Exception {
        try (InputStream png = InstrumentationRegistry.getInstrumentation().getContext().getAssets()
            .open("downloads/sample.png")) {
            assertSticker("post", "image/png", IOUtils.toByteArray(png), POST_TYPES);
        }
        assertSticker("comment", "image/gif", Base64.decode(GIF, Base64.DEFAULT), "image/gif");
        assertSticker("post", "image/webp", Base64.decode(WEBP, Base64.DEFAULT), POST_TYPES);
    }

    @Test
    public void oldConnectionsAndUnsupportedTypesCannotSubmitToTheNextEditor() throws Exception {
        Uri source = source("image/gif", Base64.decode(GIF, Base64.DEFAULT));
        InputConnection old = focus("post", POST_TYPES);
        focus("search");
        InputConnection current = focus("comment", "image/gif");
        assertFalse(commit(old, source, "image/gif"));
        assertFalse(commit(current, source, "image/png"));
        assertTrue(commit(current, source, "image/gif"));
        assertEquals("image/gif", selectedItem("comment").getString("mimeType"));
    }

    @Test
    public void providerMimeTypeMismatchReportsAnErrorToTheEditor() throws Exception {
        Uri webp = source("image/webp", Base64.decode(WEBP, Base64.DEFAULT));
        assertTrue(commit(focus("comment", "image/gif"), webp, "image/gif"));

        JSONObject failure = nextEvent("media-selection-failed", "comment");
        assertFalse(failure.has("id"));
        assertEquals("type-not-accepted", failure.getJSONObject("error").getString("code"));
    }

    @Test
    public void bulkRecoveryLeavesAnExistingFailedUploadForItsOwnEditorToClaim() throws Exception {
        SharedPreferences prefs = context.getSharedPreferences(Preferences.GLOBAL, Context.MODE_PRIVATE);
        String oldHome = prefs.getString(Preferences.HOME_LOCATION, null);
        String home = "https://127.0.0.1/" + UUID.randomUUID();
        String id = UUID.randomUUID().toString();
        MediaUploadDao dao = MediaDatabase.getInstance(context).mediaUploadDao();
        MediaUploadEntity failed = new MediaUploadEntity(id, null, home, "test-document", "picture.png",
            "image/png", 123, null, MediaUploadState.FAILED.name(), false, 1, 1);
        failed.retryable = true;
        failed.lastErrorCode = "network-failed";
        dao.insert(failed);
        try {
            prefs.edit().putString(Preferences.HOME_LOCATION, home).commit();
            scenario.onActivity(activity -> activity.<WebView>findViewById(R.id.webView).evaluateJavascript(
                "window.testUploadId = " + JSONObject.quote(id)
                    + "; Android.assignMediaUploadsToDraft('other-draft')"
                    + "; Android.assignMediaUploadToDraft(window.testUploadId, 'my-draft')", null));
            JSONObject state = nextEvent("media-upload-state", null);
            assertEquals("my-draft", state.getString("draftId"));
            assertEquals("test-document", state.getString("clientId"));
            assertEquals("FAILED", state.getString("state"));
            assertEquals("network-failed", state.getJSONObject("error").getString("code"));
            assertEquals("my-draft", dao.get(id).draftId);
        } finally {
            dao.delete(id);
            prefs.edit().putString(Preferences.HOME_LOCATION, oldHome).commit();
        }
    }

    private void assertSticker(String editor, String mimeType, byte[] bytes, String... accepted) throws Exception {
        Uri source = source(mimeType, bytes);
        assertTrue(commit(focus(editor, accepted), source, mimeType));
        JSONObject item = selectedItem(editor);
        assertEquals(mimeType, item.getString("mimeType"));
        assertEquals(bytes.length, item.getLong("size"));
        assertEquals(1, resolver.delete(source, null, null));
        originals.remove(source);

        SelectedMedia selected = new SelectedMediaStore(context).get(item.getString("id"));
        assertNotNull(selected);
        Buffer uploaded = new Buffer();
        new ContentUriRequestBody(resolver, selected.uri(), selected.mimeType(), 0, selected.size(),
            true, () -> false, null).writeTo(uploaded);
        assertArrayEquals(bytes, uploaded.readByteArray());
    }

    private Uri source(String mimeType, byte[] bytes) throws Exception {
        String name = "sticker-" + UUID.randomUUID() + "." + mimeType.substring("image/".length());
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        assertNotNull(uri);
        originals.add(uri);
        try (OutputStream output = resolver.openOutputStream(uri)) {
            output.write(bytes);
        }
        return uri;
    }

    private JSONObject selectedItem(String editor) throws Exception {
        JSONObject message = nextEvent("media-selected", editor);
        assertEquals(1, message.getJSONArray("items").length());
        JSONObject item = message.getJSONArray("items").getJSONObject(0);
        selections.add(item.getString("id"));
        return item;
    }

    private JSONObject nextEvent(String action, String editor) throws Exception {
        String message = messages.poll(15, TimeUnit.SECONDS);
        assertNotNull("Timed out waiting for " + action, message);
        JSONObject event = new JSONObject(message);
        assertEquals(message, action, event.getString("action"));
        assertEquals(editor, event.optString("stickerEditorId", null));
        return event;
    }

    private InputConnection focus(String editorId, String... types) throws Exception {
        CountDownLatch focused = new CountDownLatch(1);
        scenario.onActivity(activity -> activity.<WebView>findViewById(R.id.webView).evaluateJavascript(
            "document.getElementById(" + JSONObject.quote(editorId) + ").focus()", ignored -> focused.countDown()
        ));
        assertTrue(focused.await(10, TimeUnit.SECONDS));

        EditorInfo editor = new EditorInfo();
        InputConnection[] input = new InputConnection[1];
        long deadline = SystemClock.uptimeMillis() + 5000;
        do {
            scenario.onActivity(activity -> input[0] = activity.<WebView>findViewById(R.id.webView)
                .onCreateInputConnection(editor));
            if (input[0] != null) {
                break;
            }
            SystemClock.sleep(25);
        } while (SystemClock.uptimeMillis() < deadline);
        assertNotNull("Focused web editor has an input connection", input[0]);
        String[] advertised = editor.contentMimeTypes != null ? editor.contentMimeTypes : new String[0];
        assertEquals(new HashSet<>(Arrays.asList(types)), new HashSet<>(Arrays.asList(advertised)));
        return input[0];
    }

    private boolean commit(InputConnection input, Uri uri, String mimeType) throws Exception {
        ClipDescription description = new ClipDescription("sticker", new String[]{mimeType});
        InputContentInfo content = new InputContentInfo(uri, description, null);
        FutureTask<Boolean> result = new FutureTask<>(() ->
            input.commitContent(content, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null));
        Handler handler = input.getHandler();
        (handler != null ? handler : new Handler(Looper.getMainLooper())).post(result);
        return result.get(10, TimeUnit.SECONDS);
    }

}
