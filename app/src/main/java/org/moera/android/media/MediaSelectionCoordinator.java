package org.moera.android.media;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import org.moera.android.js.JsMessages;

/** Converts picker results into persisted, URI-free descriptors for the web client. */
public class MediaSelectionCoordinator {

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
                messages.mediaSelectionFailed("invalid-uri", "The selected item is not a content URI", generation);
                return;
            }
            if (!store.takeReadGrant(uri)) {
                executor.execute(() -> granted.forEach(store::finishPreparing));
                messages.mediaSelectionFailed("grant-failed", "Cannot retain access to the selected media", generation);
                return;
            }
            granted.add(uri);
        }
        String[] accepted = acceptTypes != null ? acceptTypes.clone() : new String[0];
        executor.execute(() -> process(granted, accepted, generation));
    }

    private void process(List<Uri> uris, String[] acceptTypes, long generation) {
        List<SelectedMediaInfo> items = new ArrayList<>();
        try {
            for (Uri uri : uris) {
                items.add(preparer.preparePicked(UUID.randomUUID().toString(), uri, acceptTypes));
            }
            if (webClientCapabilities.isCurrentNativeDocument(generation)) {
                messages.mediaSelected(items, generation, () -> executor.execute(() -> discard(items)));
            } else {
                discard(items);
            }
        } catch (MediaSelectionException e) {
            discard(items);
            messages.mediaSelectionFailed(e.getCode(), e.getMessage(), generation);
        } catch (RuntimeException e) {
            discard(items);
            messages.mediaSelectionFailed("selection-failed", "Cannot retain the selected media", generation);
        } finally {
            uris.forEach(store::finishPreparing);
        }
    }

    private void discard(List<SelectedMediaInfo> items) {
        items.forEach(item -> store.discard(item.id()));
    }

}
