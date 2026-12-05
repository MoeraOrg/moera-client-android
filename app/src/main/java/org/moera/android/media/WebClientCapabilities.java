package org.moera.android.media;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

import androidx.annotation.Nullable;
import org.json.JSONException;
import org.json.JSONObject;
import org.moera.android.util.MimeUtil;

/** Capabilities negotiated by the currently loaded top-level web document. */
public class WebClientCapabilities {

    public record StickerInput(String editorId, List<String> mimeTypes, long generation) {
    }

    private int nativeMediaUploadVersion;
    private String clientId;
    private long webClientGeneration;
    private boolean editorActive;
    private String deferredDraftId;
    private StickerInput stickerInput;

    public synchronized void set(String json) throws JSONException {
        JSONObject capabilities = new JSONObject(json);
        nativeMediaUploadVersion = capabilities.optInt("nativeMediaUpload", 0);
        if (!isNativeMediaUploadEnabled()) {
            stickerInput = null;
        }
        clientId = isNativeMediaUploadEnabled()
            && capabilities.opt("clientId") instanceof String id
            && !id.isBlank() ? id : null;
        deferredDraftId = null;
    }

    public synchronized void reset() {
        nativeMediaUploadVersion = 0;
        clientId = null;
        deferredDraftId = null;
        webClientGeneration++;
        stickerInput = null;
    }

    public synchronized boolean isNativeMediaUploadEnabled() {
        return nativeMediaUploadVersion == 1 || nativeMediaUploadVersion == 2;
    }

    public synchronized String getClientId() {
        return clientId;
    }

    /** Version 2 assigns this document's own uploads by ID and recovers older uploads in bulk. */
    @Nullable
    public synchronized String getDraftAssignmentClientId() {
        return nativeMediaUploadVersion == 2 ? clientId : null;
    }

    public synchronized long getWebClientGeneration() {
        return webClientGeneration;
    }

    public synchronized boolean isCurrentNativeDocument(long generation) {
        return isNativeMediaUploadEnabled() && webClientGeneration == generation;
    }

    @Nullable
    public synchronized StickerInput getStickerInput() {
        return stickerInput;
    }

    /** A focused body supplies its accepted MIME types. Blur clears only that body's registration. */
    public synchronized boolean setStickerInput(String editorId, String accept) {
        if (!isNativeMediaUploadEnabled() || editorId == null || editorId.isBlank()) {
            return false;
        }
        List<String> types = new ArrayList<>();
        for (String type : MimeUtil.acceptedMimeTypes(new String[]{accept})) {
            if (MimeUtil.isImageType(type) && type.length() > "image/".length() && !type.contains("*")) {
                types.add(type);
            }
        }
        if (types.isEmpty() && (stickerInput == null || !stickerInput.editorId().equals(editorId))) {
            return false;
        }
        StickerInput next = types.isEmpty()
            ? null
            : new StickerInput(editorId, Collections.unmodifiableList(types), webClientGeneration);
        if (Objects.equals(next, stickerInput)) {
            return false;
        }
        stickerInput = next;
        return true;
    }

    @Nullable
    public synchronized String setEditorActive(boolean active) {
        editorActive = active;
        if (!active) {
            return null;
        }

        String draftId = deferredDraftId;
        deferredDraftId = null;
        return draftId;
    }

    public synchronized boolean canAssignToDraft(String draftId, long generation) {
        if (!isCurrentNativeDocument(generation)) {
            return false;
        }
        if (!editorActive) {
            // An autosave in a background WebView must not claim a new foreground share.
            deferredDraftId = draftId;
        }
        return editorActive;
    }

}
