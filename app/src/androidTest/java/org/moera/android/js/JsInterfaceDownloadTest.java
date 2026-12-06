package org.moera.android.js;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.webkit.MimeTypeMap;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import org.apache.commons.io.IOUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.moera.android.MainActivity;
import org.moera.android.R;
import org.moera.android.download.DownloadFeedback;
import org.moera.android.download.DownloadService;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
public class JsInterfaceDownloadTest implements DownloadService.Listener {

    private record Result(String name, int message, Uri uri, String mimeType) {}
    private record Progress(String name, int percent) {}

    private Context context;
    private ContentResolver resolver;
    private JsInterface bridge;
    private final BlockingQueue<Result> results = new LinkedBlockingQueue<>();
    private final BlockingQueue<Progress> progress = new LinkedBlockingQueue<>();
    private final List<File> sources = new ArrayList<>();
    private final Set<Long> existingIds = new HashSet<>();

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        resolver = context.getContentResolver();
        existingIds.addAll(downloadIds());
        bridge = new JsInterface(context, null, null, null, null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> DownloadService.addListener(this));
    }

    @After
    public void tearDown() throws Exception {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> DownloadService.removeListener(this));
        for (long id : newDownloadIds()) {
            resolver.delete(ContentUris.withAppendedId(filesCollection(), id), null, null);
        }
        for (File source : sources) {
            Files.deleteIfExists(source.toPath());
        }
    }

    @Override
    public void onProgress(String name, int percent) {
        progress.add(new Progress(name, percent));
    }

    @Override
    public void onFinished(String name, int message, Uri uri, String mimeType) {
        results.add(new Result(name, message, uri, mimeType));
    }

    @Override
    public void onIdle() {
    }

    @Test
    public void savesGalleryVideoToVideoCollection() throws Exception {
        assertDownload("sample.mp4", "video/mp4", true, false,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Moera/", "video/mp4");
    }

    @Test
    public void infersVideoExtensionWhenUrlHasNone() throws Exception {
        String name = assertDownload("sample.mp4", "video/mp4", true, true,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Moera/", "video/mp4");
        assertTrue(name, name.endsWith(".mp4"));
    }

    @Test
    public void savesVideoFromFileBridgeToVideoCollection() throws Exception {
        assertDownload("sample.webm", "video/webm", false, false,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Moera/", "video/webm");
    }

    @Test
    public void savesGalleryImageToImageCollection() throws Exception {
        assertDownload("sample.png", "image/png", true, false,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/Moera/", "image/png");
    }

    @Test
    public void savesImageFromFileBridgeToImageCollection() throws Exception {
        assertDownload("sample.png", "image/png", false, false,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/Moera/", "image/png");
    }

    @Test
    public void savesOrdinaryFileToDownloads() throws Exception {
        assertDownload(null, "text/plain", false, false,
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/", "text/plain");
    }

    @Test
    public void savesAudioAttachmentToDownloads() throws Exception {
        String storedType = MimeTypeMap.getSingleton().getMimeTypeFromExtension("wav");
        assertNotNull(storedType);
        assertTrue(storedType.startsWith("audio/"));
        assertDownload("sample.wav", "audio/wav", false, false,
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/", storedType);
    }

    @Test
    public void savesNonMediaFromGalleryToDownloads() throws Exception {
        assertDownload(null, "text/plain", true, false,
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/", "text/plain");
    }

    @Test
    public void savesApplicationMp4ToVideoCollection() throws Exception {
        assertDownload("sample.mp4", "application/mp4", true, false,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Moera/", "video/mp4");
    }

    @Test
    public void savesApplicationOggToVideoCollection() throws Exception {
        assertDownload("sample.ogv", "application/ogg", true, false,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Moera/", "video/ogg");
    }

    @Test
    public void savesApplicationMatroskaToVideoCollection() throws Exception {
        assertDownload("sample.mkv", "application/x-matroska", true, false,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Moera/", "video/x-matroska");
    }

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.R)
    public void savesUnsupportedRealMediaToDownloads() throws Exception {
        assumeFalse(MimeTypeMap.getSingleton().hasMimeType("video/vnd.rn-realvideo"));
        // Android's scanner replaces the supplied MIME type using its own .rm entry.
        String scannedMimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension("rm");
        String name = assertDownload("sample.rm", "application/vnd.rn-realmedia", true, false,
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/",
            scannedMimeType != null ? scannedMimeType : "application/vnd.rn-realmedia");
        assertTrue(name, name.endsWith(".rm"));
    }

    @Test
    public void savesApplicationAsfToVideoCollection() throws Exception {
        assertDownload("sample.asf", "application/vnd.ms-asf", true, false,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/Moera/", "video/x-ms-asf");
    }

    @Test
    public void failedVideoDownloadRemovesPendingMedia() throws Exception {
        File missing = new File(context.getCacheDir(), UUID.randomUUID() + ".mp4");

        bridge.saveImage(missing.toURI().toString(), "video/mp4");

        Result result = awaitResult(R.string.save_video_failure);
        assertNull(result.uri());
        assertTrue("Failed download must not leave pending media", newDownloadIds().isEmpty());
    }

    @Test
    public void failedDocumentDownloadRemovesPendingFile() throws Exception {
        File missing = new File(context.getCacheDir(), UUID.randomUUID() + ".txt");

        bridge.saveFile(missing.toURI().toString(), missing.getName(), "text/plain");

        Result result = awaitResult(R.string.save_file_failure);
        assertEquals(missing.getName(), result.name());
        assertNull(result.uri());
        assertTrue("Failed download left an item in MediaStore", newDownloadIds().isEmpty());
    }

    @Test
    public void foregroundPdfOpensOnlyWhenTheUserTapsOpen() throws Exception {
        File source = new File(context.getCacheDir(), UUID.randomUUID() + ".pdf");
        sources.add(source);
        Files.write(source.toPath(), "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII));
        BlockingQueue<Intent> opened = new LinkedBlockingQueue<>();
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Instrumentation.ActivityMonitor viewer = new Instrumentation.ActivityMonitor() {
            @Override
            public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (ContentResolver.SCHEME_CONTENT.equals(intent.getScheme())) {
                    opened.add(intent);
                    return new Instrumentation.ActivityResult(Activity.RESULT_OK, null);
                }
                return null;
            }
        };
        try (ActivityScenario<MainActivity> scenario = openActivity()) {
            instrumentation.addMonitor(viewer);
            try {
                bridge.saveFile(source.toURI().toString(), source.getName(), "application/pdf");
                Result result = awaitResult(R.string.save_file_success);
                onView(withId(com.google.android.material.R.id.snackbar_action))
                    .check(matches(withText(R.string.download_open)));
                assertNull("The PDF opened before tapping Open", opened.poll());
                onView(withId(com.google.android.material.R.id.snackbar_action)).perform(click());
                Intent view = opened.poll(10, TimeUnit.SECONDS);
                assertNotNull("Tapping Open did not launch the viewer", view);
                assertEquals(Intent.ACTION_VIEW, view.getAction());
                assertEquals(result.uri(), view.getData());
                assertEquals("application/pdf", view.getType());
                assertTrue((view.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
            } finally {
                instrumentation.removeMonitor(viewer);
            }
        }
    }

    @Test
    public void returningWithoutNotificationPermissionReceivesTheCompletedFile() throws Exception {
        assumeFalse(context.getSystemService(NotificationManager.class).areNotificationsEnabled());
        File source = new File(context.getCacheDir(), UUID.randomUUID() + ".txt");
        sources.add(source);
        byte[] content = "Downloaded in the background".getBytes(StandardCharsets.UTF_8);
        Files.write(source.toPath(), content);
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> DownloadService.removeListener(this));

        bridge.saveFile(source.toURI().toString(), source.getName(), "text/plain");
        long deadline = SystemClock.uptimeMillis() + 10000;
        while ((newDownloadIds().isEmpty() || isDownloadServiceRunning()) && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50);
        }
        Set<Long> savedIds = newDownloadIds();
        assertEquals("The background download must have been saved before returning", 1, savedIds.size());
        assertFalse("The transfer must have finished while the listener was detached", isDownloadServiceRunning());
        assertTrue(results.isEmpty());

        instrumentation.runOnMainSync(() -> DownloadService.addListener(this));
        Result result = awaitResult(R.string.save_file_success);
        assertEquals(source.getName(), result.name());
        assertEquals("text/plain", result.mimeType());
        assertNotNull(result.uri());
        assertEquals(savedIds, Collections.singleton(ContentUris.parseId(result.uri())));
        try (InputStream input = resolver.openInputStream(result.uri())) {
            assertNotNull(input);
            assertArrayEquals(content, IOUtils.toByteArray(input));
        }
        instrumentation.runOnMainSync(() -> {
            DownloadService.removeListener(this);
            DownloadService.addListener(this);
        });
        instrumentation.waitForIdleSync();
        assertTrue("A delivered result was offered a second time", results.isEmpty());
    }

    @SuppressWarnings("deprecation") // Android still exposes a process's own running services.
    private boolean isDownloadServiceRunning() {
        for (ActivityManager.RunningServiceInfo running
            : context.getSystemService(ActivityManager.class).getRunningServices(Integer.MAX_VALUE)) {
            if (DownloadService.class.getName().equals(running.service.getClassName())) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void tappingCancelInTheAppStopsAStalledDownload() throws Exception {
        allowNotifications();
        String name = UUID.randomUUID() + ".txt";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             ActivityScenario<MainActivity> scenario = openActivity()) {
            server.setSoTimeout(10000);
            bridge.saveFile("https://127.0.0.1:" + server.getLocalPort() + "/" + name, name, "text/plain");
            // Leave the TLS handshake unanswered so the read only ends when cancellation closes the socket.
            try (Socket peer = server.accept()) {
                assertEquals(new Progress(name, -1), progress.poll(10, TimeUnit.SECONDS));
                onView(withId(R.id.downloadCancel)).perform(click());
                assertCancelledWithoutMoreInput(name);
                assertTrue("In-app cancellation left a partial file", newDownloadIds().isEmpty());
            }
        }
    }

    @Test
    public void notificationCancelsOnlyItsOwnDownloadAndDeletesThePartialFile() throws Exception {
        allowNotifications();
        String name = UUID.randomUUID() + ".txt";
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        try (ParcelFileDescriptor reader = pipe[0];
             OutputStream writer = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
            bridge.saveFile("file:///proc/self/fd/" + reader.getFd(), name, "text/plain");
            writer.write(1);
            assertEquals(new Progress(name, -1), progress.poll(10, TimeUnit.SECONDS));

            // While this download is running, a second request with the same name must finish independently.
            File source = new File(context.getCacheDir(), UUID.randomUUID() + ".txt");
            sources.add(source);
            byte[] content = "Completed attachment".getBytes(StandardCharsets.UTF_8);
            Files.write(source.toPath(), content);
            bridge.saveFile(source.toURI().toString(), name, "text/plain");
            Result completed = awaitResult(R.string.save_file_success);
            assertNotNull(completed.uri());
            assertEquals("Both the completed and partial downloads must exist", 2, newDownloadIds().size());

            StatusBarNotification ongoing = awaitNotification(name, true);
            Notification notification = ongoing.getNotification();
            assertTrue(notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE));
            Notification.Action cancel = null;
            assertNotNull(notification.actions);
            for (Notification.Action action : notification.actions) {
                if (context.getString(android.R.string.cancel).contentEquals(action.title)) {
                    cancel = action;
                }
            }
            assertNotNull("The ongoing notification needs a Cancel action", cancel);
            cancel.actionIntent.send();

            assertCancelledWithoutMoreInput(name);
            assertEquals(Collections.singleton(ContentUris.parseId(completed.uri())), newDownloadIds());
            try (InputStream input = resolver.openInputStream(completed.uri())) {
                assertNotNull(input);
                assertArrayEquals(content, IOUtils.toByteArray(input));
            }
        }
    }

    @Test
    public void downloadContinuesAfterLeavingActivityAndNotificationOpensTheSavedItem() throws Exception {
        allowNotifications();
        String name = UUID.randomUUID() + ".html";
        byte[] content = "<p>Downloaded attachment</p>".getBytes(StandardCharsets.UTF_8);
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        try (ActivityScenario<MainActivity> scenario = openActivity();
             ParcelFileDescriptor reader = pipe[0];
             OutputStream writer = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
            bridge.saveFile("file:///proc/self/fd/" + reader.getFd(), name, "text/html");
            writer.write(content, 0, 1);
            assertEquals(new Progress(name, -1), progress.poll(10, TimeUnit.SECONDS));
            scenario.onActivity(activity -> {
                assertTrue(activity.findViewById(R.id.downloadProgressPanel).isShown());
                assertTrue(activity.<TextView>findViewById(R.id.downloadProgressName).getText().toString().contains(name));
                assertTrue(activity.<ProgressBar>findViewById(R.id.downloadProgressBar).isIndeterminate());
                assertEquals(View.GONE, activity.findViewById(R.id.downloadProgressPercent).getVisibility());
            });
            scenario.moveToState(Lifecycle.State.CREATED);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> DownloadService.removeListener(this));

            awaitNotification(name, true);
            writer.write(content, 1, content.length - 1);
            writer.close();

            StatusBarNotification status = awaitNotification(name, false);
            try {
                Notification result = status.getNotification();
                assertEquals(context.getString(R.string.save_file_success),
                    result.extras.getCharSequence(Notification.EXTRA_TITLE).toString());
                assertNotNull(result.contentIntent);
                BlockingQueue<Intent> opened = new LinkedBlockingQueue<>();
                result.contentIntent.send(0, (pending, intent, code, data, extras) -> opened.add(intent), null);
                Intent view = opened.poll(10, TimeUnit.SECONDS);
                assertNotNull("Tapping the result did not send an intent", view);
                assertEquals(Intent.ACTION_VIEW, view.getAction());
                assertEquals("text/html", view.getType());
                assertTrue((view.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
                assertNotNull(view.getData());
                assertEquals(Collections.singleton(ContentUris.parseId(view.getData())), newDownloadIds());
                try (InputStream input = resolver.openInputStream(view.getData())) {
                    assertNotNull(input);
                    assertArrayEquals(content, IOUtils.toByteArray(input));
                }
            } finally {
                context.getSystemService(NotificationManager.class).cancel(status.getTag(), status.getId());
            }
        }
    }

    @Test
    public void progressPanelDisplaysTheMeasuredPercentage() {
        try (ActivityScenario<MainActivity> scenario = openActivity()) {
            scenario.onActivity(activity -> {
                DownloadFeedback feedback = new DownloadFeedback(activity, () -> {});
                feedback.start();
                try {
                    feedback.onProgress("clip.mp4", 25);
                    ProgressBar bar = activity.findViewById(R.id.downloadProgressBar);
                    TextView label = activity.findViewById(R.id.downloadProgressPercent);
                    assertFalse(bar.isIndeterminate());
                    assertEquals(25, bar.getProgress());
                    assertTrue(label.isShown());
                    assertEquals(NumberFormat.getPercentInstance(activity.getResources().getConfiguration()
                        .getLocales().get(0)).format(0.25), label.getText().toString());
                    feedback.onIdle();
                    assertEquals(View.GONE, activity.findViewById(R.id.downloadProgressPanel).getVisibility());
                } finally {
                    feedback.stop();
                }
            });
        }
    }

    private ActivityScenario<MainActivity> openActivity() {
        return ActivityScenario.launch(new Intent(context, MainActivity.class).setData(Uri.parse("about:blank")));
    }

    private void allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .grantRuntimePermission(context.getPackageName(), Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private StatusBarNotification awaitNotification(String name, boolean ongoing) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        long deadline = SystemClock.uptimeMillis() + 15000;
        do {
            for (StatusBarNotification status : manager.getActiveNotifications()) {
                Notification item = status.getNotification();
                if (ongoing == status.isOngoing()
                    && (String.valueOf(item.extras.getCharSequence(Notification.EXTRA_TITLE)).contains(name)
                        || String.valueOf(item.extras.getCharSequence(Notification.EXTRA_TEXT)).contains(name))) {
                    return status;
                }
            }
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Missing " + (ongoing ? "progress" : "result") + " notification for " + name);
    }

    private Result awaitResult(int message) throws InterruptedException {
        Result result = results.poll(30, TimeUnit.SECONDS);
        assertNotNull("Download did not report a result", result);
        assertEquals("Unexpected result for " + result.name(), message, result.message());
        return result;
    }

    private void assertCancelledWithoutMoreInput(String name) throws InterruptedException {
        Result cancelled = results.poll(5, TimeUnit.SECONDS);
        assertNotNull("Cancellation waited for more input", cancelled);
        assertEquals(name, cancelled.name());
        assertEquals(R.string.download_cancelled, cancelled.message());
        assertNull(cancelled.uri());
    }

    private String assertDownload(
        String fixture,
        String mimeType,
        boolean fromGallery,
        boolean extensionless,
        Uri collection,
        String directory,
        String storedMimeType
    ) throws Exception {
        String extension = fixture != null ? fixture.substring(fixture.lastIndexOf('.')) : ".txt";
        File source = new File(context.getCacheDir(), UUID.randomUUID() + (extensionless ? "" : extension));
        sources.add(source);
        byte[] content;
        if (fixture != null) {
            // Tiny single-frame media fixtures exercise the real MediaStore scanner.
            try (InputStream input = InstrumentationRegistry.getInstrumentation().getContext().getAssets()
                .open("downloads/" + fixture)) {
                content = IOUtils.toByteArray(input);
            }
        } else {
            content = "Downloaded document".getBytes(StandardCharsets.UTF_8);
        }
        Files.write(source.toPath(), content);

        if (fromGallery) {
            bridge.saveImage(source.toURI().toString(), mimeType);
        } else {
            bridge.saveFile(source.toURI().toString(), source.getName(), mimeType);
        }

        int message = R.string.save_file_success;
        if (collection.equals(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)) {
            message = R.string.save_video_success;
        } else if (collection.equals(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)) {
            message = R.string.save_image_success;
        }
        Result result = awaitResult(message);
        assertNotNull(result.uri());
        assertEquals(ContentResolver.SCHEME_CONTENT, result.uri().getScheme());
        Set<Long> ids = newDownloadIds();
        assertEquals("One download must be created for " + mimeType, 1, ids.size());
        long id = ids.iterator().next();
        assertEquals(id, ContentUris.parseId(result.uri()));
        Uri saved = ContentUris.withAppendedId(collection, id);
        try (Cursor cursor = resolver.query(saved, new String[]{
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.IS_PENDING
        }, null, null, null)) {
            assertNotNull(cursor);
            assertTrue("Download must be in " + collection, cursor.moveToFirst());
            assertEquals(cursor.getString(0), result.name());
            assertEquals(directory, cursor.getString(1));
            assertEquals(storedMimeType, cursor.getString(2));
            assertEquals(storedMimeType, result.mimeType());
            assertEquals(0, cursor.getInt(3));
            try (InputStream input = resolver.openInputStream(result.uri())) {
                assertNotNull(input);
                assertArrayEquals(content, IOUtils.toByteArray(input));
            }
            return cursor.getString(0);
        }
    }

    private Uri filesCollection() {
        return MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
    }

    @SuppressWarnings("deprecation") // setIncludePending also supports Android 10.
    private Set<Long> downloadIds() {
        Set<Long> ids = new HashSet<>();
        try (Cursor cursor = resolver.query(MediaStore.setIncludePending(filesCollection()),
            new String[]{MediaStore.MediaColumns._ID},
            MediaStore.MediaColumns.OWNER_PACKAGE_NAME + " = ?", new String[]{context.getPackageName()}, null)) {
            assertNotNull(cursor);
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(0));
            }
        }
        return ids;
    }

    private Set<Long> newDownloadIds() {
        Set<Long> ids = downloadIds();
        ids.removeAll(existingIds);
        return ids;
    }

}
