package org.moera.android.media;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import org.moera.android.util.MimeUtil;

/** Retains a source for the uploader while the picker or sender still grants read access. */
class MediaSelectionPreparer {

    private static final String[] VISUAL_TYPES = {"image/*", "video/*"};
    private final Context context;
    private final SelectedMediaStore store;
    private final ThumbnailGenerator thumbnailGenerator;

    MediaSelectionPreparer(Context context, SelectedMediaStore store) {
        this.context = context.getApplicationContext();
        this.store = store;
        thumbnailGenerator = new ThumbnailGenerator(this.context, store);
    }

    SelectedMediaInfo preparePicked(String id, Uri uri, String[] acceptTypes) throws MediaSelectionException {
        Metadata metadata = readMetadata(uri);
        if (!MimeUtil.matches(metadata.mimeType(), acceptTypes)) {
            throw new MediaSelectionException("type-not-accepted", "The selected media type is not accepted");
        }
        long size = metadata.size() > 0 ? metadata.size() : descriptorSize(uri);
        if (size <= 0) {
            throw new MediaSelectionException("size-unknown", "Cannot determine the selected media size");
        }
        return storeSelection(id, uri, metadata.name(), metadata.mimeType(), size, true, true);
    }

    SelectedMediaInfo prepareShared(String id, Uri uri, MediaShare share) throws MediaSelectionException {
        return prepareIncoming(id, uri, share.mimeType(), VISUAL_TYPES, share.persistable());
    }

    SelectedMediaInfo prepareIncoming(String id, Uri uri, String offeredType, String[] acceptTypes, boolean persistable)
        throws MediaSelectionException {
        if (
            !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
            || (context.getPackageName() + ".fileprovider").equals(uri.getHost())
        ) {
            throw new MediaSelectionException("invalid-uri", "The shared item must be an external content URI");
        }

        Metadata metadata = readMetadata(uri);
        String mimeType = metadata.mimeType();
        if (mimeType.equals("application/octet-stream") || mimeType.endsWith("/*")) {
            int dot = metadata.name().lastIndexOf('.');
            String inferred = dot >= 0 ? MimeUtil.extensionToMimeType(metadata.name().substring(dot)) : null;
            mimeType = inferred != null && !inferred.equals("application/octet-stream") ? inferred : offeredType;
        }
        if (mimeType == null || mimeType.endsWith("/*") || !MimeUtil.matches(mimeType, acceptTypes)) {
            throw new MediaSelectionException("type-not-accepted", "The incoming media type is not accepted");
        }
        if (metadata.size() > Integer.MAX_VALUE) {
            throw tooLarge();
        }
        if (persistable && metadata.size() > 0 && store.takeReadGrant(uri)) {
            try {
                return storeSelection(id, uri, metadata.name(), mimeType, metadata.size(), true, false);
            } finally {
                store.finishPreparing(uri);
            }
        }

        File copy = null;
        boolean stored = false;
        try {
            copy = store.createSharedFile(id);
            long size = copySource(uri, copy);
            SelectedMediaInfo item = storeSelection(id, Uri.fromFile(copy), metadata.name(), mimeType, size, false, false);
            stored = true;
            return item;
        } catch (IOException e) {
            throw new MediaSelectionException("source-unavailable", "Cannot retain the shared media", e);
        } finally {
            if (copy != null && !stored) {
                //noinspection ResultOfMethodCallIgnored
                copy.delete();
            }
        }
    }

    private SelectedMediaInfo storeSelection(
        String id, Uri uri, String name, String mimeType, long size, boolean grantPersisted, boolean requireThumbnail
    ) throws MediaSelectionException {
        if (size > Integer.MAX_VALUE) {
            throw tooLarge();
        }

        ThumbnailGenerator.Thumbnail thumbnail = null;
        try {
            thumbnail = thumbnailGenerator.create(id, uri, mimeType);
        } catch (MediaSelectionException e) {
            if (requireThumbnail) {
                throw e;
            }
            // The node can still accept formats for which Android cannot generate a preview.
        }
        String thumbnailPath = thumbnail != null ? thumbnail.path() : null;
        try {
            store.put(new SelectedMedia(id, uri, name, mimeType, size, thumbnailPath,
                System.currentTimeMillis(), grantPersisted));
        } catch (RuntimeException e) {
            if (thumbnailPath != null) {
                //noinspection ResultOfMethodCallIgnored
                new File(thumbnailPath).delete();
            }
            throw e;
        }

        return new SelectedMediaInfo(id, name, mimeType, size, thumbnail != null ? thumbnail.dataUri() : null);
    }

    private long copySource(Uri uri, File copy) throws IOException, MediaSelectionException {
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             OutputStream output = Files.newOutputStream(copy.toPath())) {
            if (input == null) {
                throw new IOException("Cannot open the shared media");
            }
            byte[] buffer = new byte[64 * 1024];
            long size = 0;
            int count;
            while ((count = input.read(buffer)) != -1) {
                size += count;
                if (size > Integer.MAX_VALUE) {
                    throw tooLarge();
                }
                output.write(buffer, 0, count);
            }
            if (size == 0) {
                throw new MediaSelectionException("size-unknown", "The shared media is empty");
            }
            return size;
        }
    }

    private static MediaSelectionException tooLarge() {
        return new MediaSelectionException("file-too-large", "The selected media exceeds the current 32-bit upload limit");
    }

    private record Metadata(String name, String mimeType, long size) {
    }

    private Metadata readMetadata(Uri uri) {
        ContentResolver resolver = context.getContentResolver();
        String mimeType = resolver.getType(uri);
        if (mimeType == null || mimeType.isBlank()) {
            mimeType = "application/octet-stream";
        }
        String name = null;
        long size = -1;
        try (Cursor cursor = resolver.query(
            uri, new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                int nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeColumn = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (nameColumn >= 0 && !cursor.isNull(nameColumn)) {
                    name = cursor.getString(nameColumn);
                }
                if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) {
                    size = cursor.getLong(sizeColumn);
                }
            }
        } catch (RuntimeException ignored) {
            // Some document providers do not implement metadata queries completely.
        }
        if (name == null || name.isBlank()) {
            name = uri.getLastPathSegment();
        }
        if (name == null || name.isBlank()) {
            name = "attachment";
        }
        return new Metadata(name, mimeType, size);
    }

    private long descriptorSize(Uri uri) throws MediaSelectionException {
        ContentResolver resolver = context.getContentResolver();
        try (AssetFileDescriptor descriptor = resolver.openAssetFileDescriptor(uri, "r")) {
            if (descriptor != null && descriptor.getLength() > 0) {
                return descriptor.getLength();
            }
        } catch (IOException | RuntimeException ignored) {
            // Fall through to ParcelFileDescriptor metadata.
        }
        try (ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "r")) {
            return descriptor != null ? descriptor.getStatSize() : -1;
        } catch (IOException | RuntimeException e) {
            throw new MediaSelectionException("source-unavailable", "Cannot open the selected media", e);
        }
    }

}
