package org.moera.android.download;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Environment;
import android.os.OperationCanceledException;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import androidx.annotation.RequiresApi;
import androidx.core.content.FileProvider;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.apache.commons.io.IOUtils;
import org.moera.android.R;
import org.moera.android.util.MimeUtil;

public final class DownloadFile {

    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
        .connectTimeout(0, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build();
    private static final String BINARY_TYPE = "application/octet-stream";

    @FunctionalInterface
    public interface Progress {

        /** The total is -1 when the source does not provide a length. */
        void update(long bytes, long total);

    }

    public record Result(Uri uri, String mimeType, int message, String name) {}

    private enum Destination {
        IMAGE(Environment.DIRECTORY_PICTURES + "/Moera", MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            R.string.save_image_success, R.string.save_image_failure),
        VIDEO(Environment.DIRECTORY_MOVIES + "/Moera", MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            R.string.save_video_success, R.string.save_video_failure),
        FILE(Environment.DIRECTORY_DOWNLOADS, null, R.string.save_file_success, R.string.save_file_failure);

        final String directory;
        final Uri gallery;
        final int successMessage;
        final int failureMessage;

        Destination(String directory, Uri gallery, int successMessage, int failureMessage) {
            this.directory = directory;
            this.gallery = gallery;
            this.successMessage = successMessage;
            this.failureMessage = failureMessage;
        }

        static Destination forType(String mimeType) {
            if (MimeUtil.isVideoType(mimeType)) {
                return VIDEO;
            }
            return MimeUtil.isImageType(mimeType) ? IMAGE : FILE;
        }

        String storedType(String mimeType) {
            return this == VIDEO ? MimeUtil.toMediaStoreMimeType(mimeType) : mimeType;
        }

        boolean canFallBack(String mimeType) {
            return this == VIDEO && !MimeTypeMap.getSingleton().hasMimeType(storedType(mimeType));
        }

        ContentValues details(String name, String type) {
            ContentValues details = new ContentValues();
            details.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            details.put(MediaStore.MediaColumns.MIME_TYPE, storedType(type));
            return details;
        }

        Result result(ContentResolver resolver, Uri uri, String type, String name, CancellationSignal cancellation) {
            String scannedType = null;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    // Publication can rename duplicates and the media scanner may refine the MIME type.
                    String[] columns = {MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE};
                    try (Cursor cursor = resolver.query(uri, columns, null, null, null, cancellation)) {
                        if (cursor != null && cursor.moveToFirst()) {
                            String displayName = cursor.getString(0);
                            if (displayName != null && !displayName.isEmpty()) {
                                name = displayName;
                            }
                            scannedType = cursor.getString(1);
                        }
                    }
                } else {
                    scannedType = resolver.getType(uri);
                }
            } catch (OperationCanceledException e) {
                throw e;
            } catch (RuntimeException ignored) {
                // The file is saved even if its provider cannot supply display metadata.
            }
            String openType = scannedType == null || scannedType.equals(BINARY_TYPE) ? storedType(type) : scannedType;
            cancellation.throwIfCanceled();
            return new Result(uri, openType, successMessage, name);
        }
    }

    private DownloadFile() {}

    public static int failureMessage(String mimeType) {
        return Destination.forType(Intent.normalizeMimeType(mimeType)).failureMessage;
    }

    public static Result save(
        Context context, String url, String fileName, String mimeType,
        CancellationSignal cancellation, Progress progress
    ) throws IOException {
        cancellation.throwIfCanceled();
        String type = Intent.normalizeMimeType(mimeType);
        if (type == null || type.isEmpty()) {
            type = BINARY_TYPE;
        }
        Destination destination = Destination.forType(type);
        try {
            URL source = new URL(url);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return saveScoped(context.getContentResolver(), source, fileName, type, destination,
                    cancellation, progress);
            }
            return saveLegacy(context, source, fileName, type, destination, cancellation, progress);
        } catch (IOException e) {
            cancellation.throwIfCanceled();
            throw e;
        } catch (IllegalArgumentException | SecurityException e) {
            cancellation.throwIfCanceled();
            throw new IOException("Cannot save download", e);
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private static Result saveScoped(
        ContentResolver resolver, URL source, String fileName, String type, Destination destination,
        CancellationSignal cancellation, Progress progress
    ) throws IOException {
        Uri uri;
        try {
            uri = insertPending(resolver, fileName, type, destination);
        } catch (IllegalArgumentException e) {
            if (!destination.canFallBack(type)) {
                throw e;
            }
            // Some versions of MediaStore reject rare video formats such as RealMedia.
            destination = Destination.FILE;
            uri = insertPending(resolver, fileName, type, destination);
        }
        if (uri == null) {
            throw new IOException("Cannot create MediaStore entry");
        }
        try {
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) {
                    throw new IOException("Cannot open download for writing");
                }
                transfer(source, out, cancellation, progress);
            }
            cancellation.throwIfCanceled();
            ContentValues published = new ContentValues();
            published.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(uri, published, null, null) != 1) {
                throw new IOException("Cannot publish download");
            }
            return destination.result(resolver, uri, type, baseName(fileName), cancellation);
        } catch (IOException | RuntimeException e) {
            removeEntry(resolver, uri, e);
            throw e;
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private static Uri insertPending(ContentResolver resolver, String name, String type, Destination destination) {
        ContentValues details = destination.details(baseName(name), type);
        details.put(MediaStore.MediaColumns.RELATIVE_PATH, destination.directory);
        details.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri collection = destination == Destination.FILE
            ? MediaStore.Downloads.EXTERNAL_CONTENT_URI : destination.gallery;
        return resolver.insert(collection, details);
    }

    private static Result saveLegacy(
        Context context, URL source, String name, String type, Destination destination,
        CancellationSignal cancellation, Progress progress
    ) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        File file = createLegacyFile(Environment.getExternalStoragePublicDirectory(destination.directory), name);
        Uri uri = null;
        try {
            try (OutputStream out = new FileOutputStream(file)) {
                transfer(source, out, cancellation, progress);
            }
            cancellation.throwIfCanceled();
            if (destination != Destination.FILE) {
                ContentValues details = destination.details(file.getName(), type);
                details.put(MediaStore.MediaColumns.DATA, file.getPath());
                try {
                    uri = resolver.insert(destination.gallery, details);
                    if (uri == null) {
                        throw new IOException("Cannot create gallery entry");
                    }
                } catch (IllegalArgumentException e) {
                    if (!destination.canFallBack(type)) {
                        throw e;
                    }
                    destination = Destination.FILE;
                    file = moveToDownloads(file, name);
                }
            }
            if (destination == Destination.FILE) {
                uri = FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", file);
            }
            return destination.result(resolver, uri, type, file.getName(), cancellation);
        } catch (IOException | RuntimeException e) {
            if (uri != null && destination != Destination.FILE) {
                removeEntry(resolver, uri, e);
            }
            removeFile(file, e);
            throw e;
        }
    }

    static String baseName(String fileName) {
        String name = fileName != null ? new File(fileName.replace('\\', '/')).getName() : "";
        return name.isEmpty() || name.equals(".") || name.equals("..") ? "download" : name;
    }

    static File createLegacyFile(File directory, String fileName) throws IOException {
        Files.createDirectories(directory.toPath());
        String name = baseName(fileName);
        File candidate = new File(directory, name);
        return candidate.createNewFile() ? candidate : File.createTempFile("moera-", "-" + name, directory);
    }

    private static File moveToDownloads(File file, String name) throws IOException {
        File directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File download = createLegacyFile(directory, name);
        try {
            Files.move(file.toPath(), download.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return download;
        } catch (IOException | RuntimeException e) {
            removeFile(download, e);
            throw e;
        }
    }

    private static void removeEntry(ContentResolver resolver, Uri uri, Throwable failure) {
        try {
            resolver.delete(uri, null, null);
        } catch (RuntimeException e) {
            failure.addSuppressed(e);
        }
    }

    private static void removeFile(File file, Throwable failure) {
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException | RuntimeException e) {
            failure.addSuppressed(e);
        }
    }

    private static void transfer(URL source, OutputStream out, CancellationSignal cancellation, Progress progress)
        throws IOException {
        cancellation.throwIfCanceled();
        if (source.getProtocol().equals("http") || source.getProtocol().equals("https")) {
            Call call = HTTP.newCall(new Request.Builder().url(source).build());
            cancellation.setOnCancelListener(call::cancel);
            try (Response response = call.execute()) {
                ResponseBody body = response.body();
                if (!response.isSuccessful() || body == null) {
                    throw new IOException("Download failed with HTTP " + response.code());
                }
                copy(body.byteStream(), out, body.contentLength(), cancellation, progress);
            } finally {
                cancellation.setOnCancelListener(null);
            }
            return;
        }

        if (source.getProtocol().equals("file") && (source.getHost().isEmpty() || source.getHost().equals("localhost"))) {
            File file = new File(Uri.decode(source.getPath()));
            // A channel-backed stream supports asynchronous close even during a blocked pipe read.
            copyCancellable(Files.newInputStream(file.toPath()), out, file.isFile() ? file.length() : -1L,
                cancellation, progress);
        } else {
            URLConnection connection = source.openConnection();
            long length = connection.getContentLengthLong();
            copyCancellable(connection.getInputStream(), out, length, cancellation, progress);
        }
    }

    private static void copyCancellable(
        InputStream in, OutputStream out, long length, CancellationSignal cancellation, Progress progress
    ) throws IOException {
        try (in) {
            cancellation.setOnCancelListener(() -> IOUtils.closeQuietly(in));
            try {
                copy(in, out, length, cancellation, progress);
            } finally {
                cancellation.setOnCancelListener(null);
            }
        }
    }

    private static void copy(
        InputStream in, OutputStream out, long total, CancellationSignal cancellation, Progress progress
    ) throws IOException {
        long bytes = 0;
        byte[] buffer = new byte[64 * 1024];
        progress.update(0, total);
        while (true) {
            cancellation.throwIfCanceled();
            int count = in.read(buffer);
            if (count == -1) {
                break;
            }
            out.write(buffer, 0, count);
            bytes += count;
            progress.update(bytes, total);
        }
        if (total >= 0 && bytes != total) {
            throw new IOException("Expected " + total + " bytes, received " + bytes);
        }
    }

}
