package org.moera.android.media;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import android.content.ClipDescription;
import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputContentInfo;
import androidx.annotation.Nullable;
import org.moera.android.js.JsMessages;

/** Retains media from the picker or keyboard and delivers URI-free descriptors to the web client. */
public class MediaSelectionCoordinator {

    private interface Preparation {
        SelectedMediaInfo prepare(String id, Uri uri) throws MediaSelectionException;
    }

    private static final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final SelectedMediaStore store;
    private final MediaSelectionPreparer preparer;
    private final JsMessages messages;
    private final WebClientCapabilities webClientCapabilities;

    public MediaSelectionCoordinator(
        Context context,
        SelectedMediaStore store,
        JsMessages messages,
        WebClientCapabilities webClientCapabilities
    ) {
        this.store = store;
        this.messages = messages;
        this.webClientCapabilities = webClientCapabilities;
        preparer = new MediaSelectionPreparer(context, store);
    }

    public void select(List<Uri> uris, String[] acceptTypes) {
        if (uris.isEmpty() || !webClientCapabilities.isNativeMediaUploadEnabled()) {
            return;
        }

        long generation = webClientCapabilities.getWebClientGeneration();
        List<Uri> granted = new ArrayList<>();
        for (Uri uri : uris) {
            if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
                executor.execute(() -> granted.forEach(store::finishPreparing));
                messages.mediaSelectionFailed(
                    "invalid-uri", "The selected item is not a content URI", null, generation
                );
                return;
            }
            if (!store.takeReadGrant(uri)) {
                executor.execute(() -> granted.forEach(store::finishPreparing));
                messages.mediaSelectionFailed(
                    "grant-failed", "Cannot retain access to the selected media", null, generation
                );
                return;
            }
            granted.add(uri);
        }
        String[] accepted = acceptTypes != null ? acceptTypes.clone() : new String[0];
        prepare(granted, null, generation,
            (id, uri) -> preparer.preparePicked(id, uri, accepted),
            () -> granted.forEach(store::finishPreparing));
    }

    public boolean commitSticker(WebClientCapabilities.StickerInput input, InputContentInfo content, int flags) {
        // Keyboards can still hold a connection created for an earlier focus session.
        if (webClientCapabilities.getStickerInput() != input || content == null
            || !ContentResolver.SCHEME_CONTENT.equals(content.getContentUri().getScheme())) {
            return false;
        }

        String type = offeredImageType(content.getDescription(), input.mimeTypes());
        if (type == null) {
            return false;
        }

        boolean grant = (flags & InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION) != 0;
        if (grant) {
            try {
                content.requestPermission();
            } catch (RuntimeException e) {
                messages.mediaSelectionFailed(
                    "grant-failed", "Cannot read the sticker", input.editorId(), input.generation()
                );
                return false;
            }
        }

        String[] accepted = input.mimeTypes().toArray(new String[0]);
        prepare(List.of(content.getContentUri()), input.editorId(), input.generation(),
            (id, uri) -> preparer.prepareIncoming(id, uri, type, accepted, false),
            () -> {
                if (grant) {
                    content.releasePermission();
                }
            }
        );

        return true;
    }

    @Nullable
    private static String offeredImageType(ClipDescription description, List<String> accepted) {
        String wildcard = null;
        for (int i = 0; i < description.getMimeTypeCount(); i++) {
            String offered = description.getMimeType(i);
            if (accepted.contains(offered)) {
                return offered;
            }
            if ("image/*".equals(offered)) {
                wildcard = offered; // The provider must still supply an accepted concrete type.
            }
        }
        return wildcard;
    }

    private void prepare(
        List<Uri> uris,
        @Nullable String stickerEditorId,
        long generation,
        Preparation preparation,
        Runnable release
    ) {
        executor.execute(() -> {
            List<SelectedMediaInfo> items = new ArrayList<>();
            try {
                for (Uri uri : uris) {
                    items.add(preparation.prepare(UUID.randomUUID().toString(), uri));
                }
                if (webClientCapabilities.isCurrentNativeDocument(generation)) {
                    messages.mediaSelected(
                        items, stickerEditorId, generation, () -> executor.execute(() -> discard(items))
                    );
                } else {
                    discard(items);
                }
            } catch (MediaSelectionException e) {
                discard(items);
                messages.mediaSelectionFailed(e.getCode(), e.getMessage(), stickerEditorId, generation);
            } catch (RuntimeException e) {
                discard(items);
                messages.mediaSelectionFailed(
                    "selection-failed", "Cannot retain the selected media", stickerEditorId, generation
                );
            } finally {
                release.run();
            }
        });
    }

    private void discard(List<SelectedMediaInfo> items) {
        items.forEach(item -> store.discard(item.id()));
    }

}
