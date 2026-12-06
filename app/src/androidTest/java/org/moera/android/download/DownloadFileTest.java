package org.moera.android.download;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.provider.MediaStore;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import org.apache.commons.io.IOUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.moera.android.R;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
public class DownloadFileTest {

    private final Context context = ApplicationProvider.getApplicationContext();
    private final ContentResolver resolver = context.getContentResolver();
    private final String uniqueName = UUID.randomUUID().toString();
    private final String name = uniqueName + ".txt";
    private final CancellationSignal cancellation = new CancellationSignal();
    private final byte[] content = new byte[256 * 1024];
    private File source;

    @Before
    public void setUp() throws IOException {
        source = File.createTempFile("download", ".txt", context.getCacheDir());
        content[0] = 1;
        content[content.length - 1] = 2;
        Files.write(source.toPath(), content);
    }

    @After
    public void cleanUp() throws IOException {
        for (Uri copy : savedCopies()) {
            resolver.delete(copy, null, null);
        }
        Files.deleteIfExists(source.toPath());
    }

    @Test
    public void reportsByteProgressAndReturnsAnOpenableFile() throws Exception {
        List<Long> written = new ArrayList<>();
        DownloadFile.Result saved = save((bytes, total) -> {
            assertEquals(content.length, total);
            written.add(bytes);
        });

        assertEquals(0L, (long) written.get(0));
        assertTrue("Must report intermediate progress", written.size() > 2);
        for (int i = 1; i < written.size(); i++) {
            assertTrue(written.get(i) > written.get(i - 1));
        }
        assertEquals(content.length, (long) written.get(written.size() - 1));
        assertEquals("content", saved.uri().getScheme());
        assertEquals("text/plain", saved.mimeType());
        assertEquals(R.string.save_file_success, saved.message());
        try (InputStream in = resolver.openInputStream(saved.uri())) {
            assertNotNull(in);
            assertArrayEquals(content, IOUtils.toByteArray(in));
        }
    }

    @Test
    public void cancelOnLastWriteRemovesThePendingDownload() {
        assertThrows(OperationCanceledException.class, () -> save((bytes, total) -> {
            if (bytes == total) {
                cancellation.cancel();
            }
        }));

        assertTrue(savedCopies().isEmpty());
    }

    @Test
    public void duplicateDownloadReportsItsNewDisplayNameAndPreservesTheOriginal() throws Exception {
        DownloadFile.Result first = save((bytes, total) -> {});
        Files.write(source.toPath(), new byte[]{3});
        DownloadFile.Result second = save((bytes, total) -> {});

        assertEquals(name, first.name());
        assertNotEquals(first.name(), second.name());
        try (Cursor cursor = resolver.query(second.uri(), new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
            null, null, null)) {
            assertNotNull(cursor);
            assertTrue(cursor.moveToFirst());
            assertEquals(cursor.getString(0), second.name());
        }
        try (InputStream in = resolver.openInputStream(first.uri())) {
            assertNotNull(in);
            assertArrayEquals(content, IOUtils.toByteArray(in));
        }
    }

    @Test
    public void shortSourceFailsAndRemovesThePendingDownload() {
        assertThrows(IOException.class, () -> save((bytes, total) -> {
            if (bytes == 0) {
                try {
                    Files.write(source.toPath(), new byte[]{1});
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }));

        assertTrue(savedCopies().isEmpty());
    }

    @Test
    public void cancelInterruptsAStalledNetworkRequest() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(5000);
            // The peer accepts the connection and leaves the TLS handshake unanswered.
            String url = "https://127.0.0.1:" + server.getLocalPort() + "/file";
            FutureTask<DownloadFile.Result> download = new FutureTask<>(() ->
                DownloadFile.save(context, url, name, "text/plain", cancellation, (bytes, total) -> {}));
            new Thread(download).start();
            try (Socket connection = server.accept()) {
                connection.setSoTimeout(5000);
                assertTrue(connection.getInputStream().read() >= 0);
                cancellation.cancel();
                ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> download.get(3, TimeUnit.SECONDS));
                assertTrue(failure.getCause().toString(), failure.getCause() instanceof OperationCanceledException);
            } finally {
                cancellation.cancel();
            }
        }
        assertTrue(savedCopies().isEmpty());
    }

    private DownloadFile.Result save(DownloadFile.Progress progress) throws IOException {
        return DownloadFile.save(context, source.toURI().toString(), name, "text/plain", cancellation, progress);
    }

    private List<Uri> savedCopies() {
        Uri files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL);
        List<Uri> copies = new ArrayList<>();
        try (Cursor cursor = resolver.query(MediaStore.setIncludePending(files),
            new String[]{MediaStore.MediaColumns._ID}, MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
            new String[]{"%" + uniqueName + "%"}, null)) {
            assertNotNull(cursor);
            while (cursor.moveToNext()) {
                copies.add(ContentUris.withAppendedId(files, cursor.getLong(0)));
            }
        }
        return copies;
    }

}
