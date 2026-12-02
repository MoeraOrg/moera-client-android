package org.moera.android.settings;

import static org.junit.Assert.assertEquals;

import java.io.IOException;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.moera.android.Preferences;

@RunWith(AndroidJUnit4.class)
public class SettingsTest {

    @Test
    public void readsStoredSettingsWithUnknownFields() throws IOException {
        Context context = ApplicationProvider.getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences(Preferences.GLOBAL, Context.MODE_PRIVATE);
        String previous = prefs.getString(Preferences.SETTINGS, null);
        try {
            prefs.edit().putString(Preferences.SETTINGS,
                "[{\"name\":\"mobile.notifications.enabled\",\"value\":\"false\",\"extra\":true}]").apply();

            Settings settings = new Settings(context);
            assertEquals(Boolean.FALSE, settings.getBool("mobile.notifications.enabled"));
            assertEquals("[{\"name\":\"mobile.notifications.enabled\",\"value\":\"false\"}]", settings.toString());
        } finally {
            prefs.edit().putString(Preferences.SETTINGS, previous).apply();
        }
    }

}
