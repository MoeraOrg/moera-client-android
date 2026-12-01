package org.moera.android.media;

import androidx.annotation.Nullable;
import org.json.JSONException;
import org.json.JSONObject;

/** Capabilities negotiated by the currently loaded top-level web document. */
public class WebClientCapabilities {

    private boolean nativeMediaUpload;
    private String clientId;
    private long webClientGeneration;
    private boolean editorActive;
    private String deferredDraftId;

    public synchronized void set(String json) throws JSONException {
        JSONObject capabilities = new JSONObject(json);
        nativeMediaUpload = capabilities.optInt("nativeMediaUpload", 0) == 1;
        clientId = nativeMediaUpload ? capabilities.optString("clientId", null) : null;
        deferredDraftId = null;
        if (clientId != null && clientId.isBlank()) {
            clientId = null;
        }
    }

    public synchronized void reset() {
        nativeMediaUpload = false;
        clientId = null;
        deferredDraftId = null;
        webClientGeneration++;
    }

    public synchronized boolean isNativeMediaUploadEnabled() {
        return nativeMediaUpload;
    }

    public synchronized String getClientId() {
        return clientId;
    }

    public synchronized long getWebClientGeneration() {
        return webClientGeneration;
    }

    public synchronized boolean isCurrentNativeDocument(long generation) {
        return nativeMediaUpload && webClientGeneration == generation;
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
