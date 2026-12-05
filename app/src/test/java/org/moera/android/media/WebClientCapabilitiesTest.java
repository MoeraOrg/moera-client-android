package org.moera.android.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.json.JSONException;
import org.junit.Test;

public class WebClientCapabilitiesTest {

    @Test
    public void enablesNativeSelectionOnlyForExplicitVersion() throws JSONException {
        WebClientCapabilities capabilities = new WebClientCapabilities();

        capabilities.set("{\"nativeMediaUpload\":1,\"clientId\":\"browser-id\"}");

        assertTrue(capabilities.isNativeMediaUploadEnabled());
        assertEquals("browser-id", capabilities.getClientId());
        assertNull(capabilities.getDraftAssignmentClientId());

        capabilities.set("{\"nativeMediaUpload\":2,\"clientId\":\"other\"}");

        assertTrue(capabilities.isNativeMediaUploadEnabled());
        assertEquals("other", capabilities.getClientId());
        assertEquals("other", capabilities.getDraftAssignmentClientId());

        capabilities.set("{\"nativeMediaUpload\":2,\"clientId\":null}");
        assertTrue(capabilities.isNativeMediaUploadEnabled());
        assertNull(capabilities.getDraftAssignmentClientId());

        capabilities.set("{\"nativeMediaUpload\":3}");

        assertFalse(capabilities.isNativeMediaUploadEnabled());
        assertNull(capabilities.getClientId());
    }

    @Test
    public void resetRequiresEveryDocumentToOptInAgain() throws JSONException {
        WebClientCapabilities capabilities = new WebClientCapabilities();
        capabilities.set("{\"nativeMediaUpload\":1,\"clientId\":\"browser-id\"}");
        long previousGeneration = capabilities.getWebClientGeneration();

        capabilities.reset();

        assertFalse(capabilities.isNativeMediaUploadEnabled());
        assertFalse(capabilities.isCurrentNativeDocument(previousGeneration));
        assertNull(capabilities.getClientId());
    }

    @Test
    public void onlyTheOwningEditorCanClearStickerInput() throws JSONException {
        WebClientCapabilities capabilities = new WebClientCapabilities();
        assertFalse(capabilities.setStickerInput("post", "image/png"));
        capabilities.set("{\"nativeMediaUpload\":1}");

        assertTrue(capabilities.setStickerInput("post", "image/png,image/gif"));
        assertTrue(capabilities.setStickerInput("comment", "image/webp,video/mp4,image/webp,*/*"));
        assertFalse(capabilities.setStickerInput("post", ""));
        var comment = capabilities.getStickerInput();
        assertEquals("comment", comment.editorId());
        assertEquals(List.of("image/webp"), comment.mimeTypes());
        assertFalse(capabilities.setStickerInput("comment", "image/webp"));
        assertTrue(capabilities.setStickerInput("comment", ""));
        assertNull(capabilities.getStickerInput());
    }

    @Test
    public void navigatingOrDisablingNativeMediaRevokesStickerInput() throws JSONException {
        WebClientCapabilities capabilities = new WebClientCapabilities();
        capabilities.set("{\"nativeMediaUpload\":1}");
        capabilities.setStickerInput("post", "image/png");
        long generation = capabilities.getStickerInput().generation();
        capabilities.reset();
        assertNull(capabilities.getStickerInput());
        assertFalse(capabilities.isCurrentNativeDocument(generation));

        capabilities.set("{\"nativeMediaUpload\":1}");
        capabilities.setStickerInput("comment", "image/gif");
        capabilities.set("{}");
        assertNull(capabilities.getStickerInput());
    }

    @Test
    public void backgroundEditorDefersDraftClaimUntilItReturns() throws JSONException {
        WebClientCapabilities capabilities = new WebClientCapabilities();
        capabilities.set("{\"nativeMediaUpload\":1}");
        long generation = capabilities.getWebClientGeneration();

        assertFalse(capabilities.canAssignToDraft("draft", generation));
        assertEquals("draft", capabilities.setEditorActive(true));
        assertTrue(capabilities.canAssignToDraft("draft", generation));
        capabilities.setEditorActive(false);
        assertFalse(capabilities.canAssignToDraft("old", generation));
        capabilities.reset();
        assertNull(capabilities.setEditorActive(true));
        assertFalse(capabilities.canAssignToDraft("old", generation));
    }

}
