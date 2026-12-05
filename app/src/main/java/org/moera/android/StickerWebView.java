package org.moera.android;

import android.content.Context;
import android.os.Bundle;
import android.util.AttributeSet;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputContentInfo;
import android.webkit.WebView;
import androidx.annotation.Nullable;
import org.moera.android.media.MediaSelectionCoordinator;
import org.moera.android.media.WebClientCapabilities;

public class StickerWebView extends WebView {

    private WebClientCapabilities capabilities;
    private MediaSelectionCoordinator mediaSelection;

    public StickerWebView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setStickerInputHandler(WebClientCapabilities capabilities, MediaSelectionCoordinator mediaSelection) {
        this.capabilities = capabilities;
        this.mediaSelection = mediaSelection;
    }

    @Override
    @Nullable
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        InputConnection connection = super.onCreateInputConnection(outAttrs);
        var input = capabilities != null ? capabilities.getStickerInput() : null;
        if (connection == null || input == null) {
            return connection;
        }
        outAttrs.contentMimeTypes = input.mimeTypes().toArray(new String[0]);
        return new InputConnectionWrapper(connection, false) {
            @Override
            public boolean commitContent(InputContentInfo content, int flags, Bundle opts) {
                return mediaSelection.commitSticker(input, content, flags);
            }
        };
    }

}
