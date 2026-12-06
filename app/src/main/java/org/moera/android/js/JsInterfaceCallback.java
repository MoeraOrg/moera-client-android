package org.moera.android.js;

public interface JsInterfaceCallback {

    void updatePushRelay();

    void requestUploadNotificationPermission();

    void onBack();

    String getSharedText();

    String getSharedTextType();

    void withWritePermission(Runnable granted, Runnable denied);

    void toast(String text);

    void setSwipeRefreshEnabled(boolean enabled);

    void restartStickerInput();

    void changeLanguage(String lang);

}
