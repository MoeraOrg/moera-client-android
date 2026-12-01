package org.moera.android.media;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import androidx.annotation.Nullable;
import org.moera.android.media.database.MediaDatabase;
import org.moera.android.media.database.SelectedMediaDao;
import org.moera.android.media.database.SelectedMediaEntity;

/** Persists selected sources until upload ownership is transferred or the selection is discarded. */
public class SelectedMediaStore {

    // Android grants belong to the app. Selections of the same URI share a single grant.
    private static final Map<Uri, Integer> pendingReadGrants = new HashMap<>();
    private final Context context;
    private final SelectedMediaDao dao;
    private final File thumbnailDirectory;

    public SelectedMediaStore(Context context) {
        this.context = context.getApplicationContext();
        dao = MediaDatabase.getInstance(this.context).selectedMediaDao();
        thumbnailDirectory = new File(this.context.getFilesDir(), "media-thumbnails");
    }

    public File getThumbnailDirectory() throws IOException {
        if (!thumbnailDirectory.exists() && !thumbnailDirectory.mkdirs() && !thumbnailDirectory.isDirectory()) {
            throw new IOException("Cannot create thumbnail directory");
        }
        return thumbnailDirectory;
    }

    public void put(SelectedMedia media) {
        dao.insert(toEntity(media));
    }

    boolean takeReadGrant(Uri uri) {
        synchronized (pendingReadGrants) {
            try {
                context.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (RuntimeException e) {
                return false;
            }
            pendingReadGrants.merge(uri, 1, Integer::sum);
            return true;
        }
    }

    void finishPreparing(Uri uri) {
        synchronized (pendingReadGrants) {
            pendingReadGrants.computeIfPresent(uri, (key, count) -> count == 1 ? null : count - 1);
            releaseUnusedGrant(uri);
        }
    }

    private static File sharedDirectory(Context context) {
        return new File(context.getNoBackupFilesDir(), "shared-media");
    }

    File createSharedFile(String id) throws IOException {
        File directory = sharedDirectory(context);
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Cannot create shared media directory");
        }
        return new File(directory, id);
    }

    static boolean isSharedCopy(Context context, SelectedMedia media) {
        File file = new File(sharedDirectory(context), media.id());
        return file.getName().equals(media.id()) && Uri.fromFile(file).equals(media.uri());
    }

    @Nullable
    public SelectedMedia get(String id) {
        SelectedMediaEntity entity = dao.get(id);
        return entity != null ? fromEntity(entity) : null;
    }

    public void discard(String id) {
        SelectedMedia media;
        synchronized (pendingReadGrants) {
            media = get(id);
            if (media == null || dao.delete(id) == 0) {
                return;
            }
            if (media.grantPersisted()) {
                releaseUnusedGrant(media.uri());
            }
        }
        if (isSharedCopy(context, media)) {
            //noinspection ResultOfMethodCallIgnored
            new File(sharedDirectory(context), id).delete();
        }
        deleteThumbnail(media.thumbnailPath());
    }

    public void discardOlderThan(long timestamp) {
        for (SelectedMediaEntity media : dao.getOlderThan(timestamp)) {
            discard(media.id);
        }
        // A process death during import can leave a partial copy before its row is inserted.
        File[] files = sharedDirectory(context).listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.lastModified() < timestamp && dao.get(file.getName()) == null) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
            }
        }
    }

    private static SelectedMediaEntity toEntity(SelectedMedia media) {
        return new SelectedMediaEntity(
            media.id(),
            media.uri().toString(),
            media.displayName(),
            media.mimeType(),
            media.size(),
            media.thumbnailPath(),
            media.createdAt(),
            media.grantPersisted()
        );
    }

    private static SelectedMedia fromEntity(SelectedMediaEntity entity) {
        return new SelectedMedia(
            entity.id,
            Uri.parse(entity.uri),
            entity.displayName,
            entity.mimeType,
            entity.size,
            entity.thumbnailPath,
            entity.createdAt,
            entity.grantPersisted
        );
    }

    private void releaseUnusedGrant(Uri uri) {
        if (pendingReadGrants.containsKey(uri) || dao.hasUri(uri.toString())) {
            return;
        }
        try {
            context.getContentResolver().releasePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            );
        } catch (RuntimeException ignored) {
            // The provider or the system may already have revoked the grant.
        }
    }

    private void deleteThumbnail(@Nullable String path) {
        if (path == null) {
            return;
        }
        try {
            File thumbnail = new File(path).getCanonicalFile();
            File directory = thumbnailDirectory.getCanonicalFile();
            if (directory.equals(thumbnail.getParentFile())) {
                //noinspection ResultOfMethodCallIgnored
                thumbnail.delete();
            }
        } catch (IOException ignored) {
            // Cleanup is best effort; no user data is exposed if it fails.
        }
    }

}
