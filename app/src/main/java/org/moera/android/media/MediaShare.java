package org.moera.android.media;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.core.content.IntentCompat;
import org.moera.android.util.MimeUtil;

/** Media delivered by an Android share intent, in the sender's order. */
public record MediaShare(List<Uri> uris, String mimeType, boolean persistable) {

    public static boolean isShare(Intent intent) {
        return Intent.ACTION_SEND.equals(intent.getAction()) || Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction());
    }

    public static Intent forRecreation(Intent intent, boolean handled) {
        Intent saved = intent.cloneFilter().setFlags(intent.getFlags());
        CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (text != null) {
            saved.putExtra(Intent.EXTRA_TEXT, text.toString());
        }
        MediaShare share = handled ? null : from(intent);
        if (share != null && !share.uris().isEmpty()) {
            // Preserve the streams even when this share replaced the original launch intent.
            ClipData clip = ClipData.newRawUri(null, share.uris().get(0));
            for (int i = 1; i < share.uris().size(); i++) {
                clip.addItem(new ClipData.Item(share.uris().get(i)));
            }
            saved.setClipData(clip);
        }
        return saved;
    }

    @Nullable
    public static MediaShare from(Intent intent) {
        String type = intent.getType();
        if (!isShare(intent) || !(MimeUtil.isImageType(type) || MimeUtil.isVideoType(type) || "*/*".equals(type))) {
            return null;
        }

        var uris = new LinkedHashSet<Uri>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            List<?> streams = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri.class);
            if (streams != null) {
                for (Object stream : streams) {
                    if (stream instanceof Uri uri) {
                        uris.add(uri);
                    }
                }
            }
        } else {
            Uri uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri.class);
            if (uri != null) {
                uris.add(uri);
            }
        }
        ClipData clip = intent.getClipData();
        if (uris.isEmpty() && clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) {
                    uris.add(uri);
                }
            }
        }

        return new MediaShare(
            new ArrayList<>(uris), type, (intent.getFlags() & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0
        );
    }

}
