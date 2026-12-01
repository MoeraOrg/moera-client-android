package org.moera.android.media;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import android.content.ClipData;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.webkit.WebView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import okio.Buffer;
import org.apache.commons.io.IOUtils;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.moera.android.MainActivity;
import org.moera.android.Preferences;
import org.moera.android.R;
import org.moera.android.media.api.ContentUriRequestBody;
import org.moera.android.media.database.MediaDatabase;
import org.moera.android.media.database.MediaUploadDao;
import org.moera.android.media.database.MediaUploadEntity;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
public class MediaShareTest {

    @Test
    public void singleStreamAndCaptionSurviveRecreation() {
        Uri image = Uri.parse("content://gallery/photo");
        Intent intent = new Intent(Intent.ACTION_SEND).setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, image).putExtra(Intent.EXTRA_TEXT, "Caption");
        intent.setClipData(ClipData.newRawUri("Preview", Uri.parse("content://gallery/preview")));

        assertEquals(List.of(image), MediaShare.from(intent).uris());
        Intent restored = MediaShare.forRecreation(intent, false);
        assertEquals(List.of(image), MediaShare.from(restored).uris());
        assertEquals("Caption", restored.getStringExtra(Intent.EXTRA_TEXT));
        assertNull(MediaShare.from(new Intent(Intent.ACTION_SEND).setType("text/plain")));
    }

    @Test
    public void readsMultipleStreamsInSenderOrder() {
        Uri photo = Uri.parse("content://gallery/photo");
        Uri video = Uri.parse("content://gallery/video");
        Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, new ArrayList<>(List.of(video, photo, video)));

        assertEquals(List.of(video, photo), MediaShare.from(intent).uris());
    }

    @Test
    public void sharedImageAndVideoAreRecoverableBeforeComposeOpensAndAreQueuedOnlyOnce() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences(Preferences.GLOBAL, Context.MODE_PRIVATE);
        String oldHome = prefs.getString(Preferences.HOME_LOCATION, null);
        String oldToken = prefs.getString(Preferences.HOME_TOKEN, null);
        boolean askedForNotifications = prefs.getBoolean(Preferences.UPLOAD_NOTIFICATION_PERMISSION_REQUESTED, false);
        String home = "https://127.0.0.1/" + UUID.randomUUID();
        MediaUploadDao dao = MediaDatabase.getInstance(context).mediaUploadDao();
        List<Uri> originals = new ArrayList<>();
        List<String> extensions = List.of("png", "mp4");
        List<String> types = List.of("image/png", "video/mp4");
        List<Uri> collections = List.of(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI);
        List<String> names = new ArrayList<>();
        List<byte[]> contents = new ArrayList<>();
        try {
            for (int i = 0; i < extensions.size(); i++) {
                try (InputStream input = InstrumentationRegistry.getInstrumentation().getContext()
                    .getAssets().open("downloads/sample." + extensions.get(i))) {
                    contents.add(IOUtils.toByteArray(input));
                }
                names.add("share-" + UUID.randomUUID() + "." + extensions.get(i));
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, names.get(i));
                values.put(MediaStore.MediaColumns.MIME_TYPE, types.get(i));
                Uri uri = context.getContentResolver().insert(collections.get(i), values);
                assertNotNull(uri);
                originals.add(uri);
                try (OutputStream output = context.getContentResolver().openOutputStream(uri)) {
                    output.write(contents.get(i));
                }
            }
            prefs.edit().putString(Preferences.HOME_LOCATION, home).putString(Preferences.HOME_TOKEN, "test")
                .putBoolean(Preferences.UPLOAD_NOTIFICATION_PERMISSION_REQUESTED, true).commit();
            ClipData clip = new ClipData("Media", types.toArray(new String[0]), new ClipData.Item(originals.get(0)));
            clip.addItem(new ClipData.Item(originals.get(1)));
            clip.addItem(new ClipData.Item(originals.get(0)));
            Intent intent = new Intent(context, MainActivity.class).setAction(Intent.ACTION_SEND_MULTIPLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.setClipData(clip);
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(intent)) {
                waitForCompose(scenario);
                List<MediaUploadEntity> uploads = dao.getRetained(home);
                assertEquals(2, uploads.size());
                for (Uri uri : originals) {
                    context.getContentResolver().delete(uri, null, null);
                }
                originals.clear();
                for (int i = 0; i < uploads.size(); i++) {
                    MediaUploadEntity upload = uploads.get(i);
                    assertNull(upload.draftId);
                    assertEquals(names.get(i), upload.displayName);
                    assertEquals(types.get(i), upload.mimeType);
                    assertNotEquals("scheduler-unavailable", upload.lastErrorCode);
                    SelectedMedia source = new SelectedMediaStore(context).get(upload.mediaId);
                    assertNotNull(source);
                    Buffer sent = new Buffer();
                    new ContentUriRequestBody(context.getContentResolver(), source.uri(), source.mimeType(),
                        0, source.size(), true, () -> false, null).writeTo(sent);
                    assertArrayEquals(contents.get(i), sent.readByteArray());
                }
                scenario.recreate();
                waitForCompose(scenario);
                assertEquals(2, dao.getRetained(home).size());
            }
        } finally {
            for (Uri uri : originals) {
                context.getContentResolver().delete(uri, null, null);
            }
            for (MediaUploadEntity upload : dao.getRetained(home)) {
                MediaUploadOperations.getInstance(context).cancel(upload.mediaId);
            }
            prefs.edit().putString(Preferences.HOME_LOCATION, oldHome)
                .putString(Preferences.HOME_TOKEN, oldToken)
                .putBoolean(Preferences.UPLOAD_NOTIFICATION_PERMISSION_REQUESTED, askedForNotifications).commit();
        }
    }

    private static void waitForCompose(ActivityScenario<MainActivity> scenario) {
        String[] url = {null};
        long deadline = SystemClock.elapsedRealtime() + 15000;
        do {
            scenario.onActivity(activity -> url[0] = activity.<WebView>findViewById(R.id.webView).getUrl());
            if (url[0] != null && url[0].endsWith("/compose")) {
                return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Expected /compose, got " + url[0]);
    }

}
