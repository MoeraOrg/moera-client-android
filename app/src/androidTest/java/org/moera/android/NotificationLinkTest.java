package org.moera.android;

import static org.junit.Assert.assertEquals;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class NotificationLinkTest {

    private final Context context = ApplicationProvider.getApplicationContext();
    private final SharedPreferences prefs = context.getSharedPreferences("notification-link-test", Context.MODE_PRIVATE);
    private final Uri client = Uri.parse(context.getString(R.string.web_client_url));
    private final Uri devClient = Uri.parse(context.getString(R.string.web_client_dev_url));

    @Test
    public void notificationUsesSameClientAsAppLink() {
        String route = "/@Alice%20Smith/alice.example/post/123?comment=a%2Fb&read=456#reply";
        Uri link = Uri.parse("https://moera.page" + route);
        Intent tap = new Intent(context, MainActivity.class).setData(link).putExtra(Actions.EXTRA_STORY_ID, "456");

        assertEquals(client + route, MainActivity.getWebViewUrl(tap, prefs, client));
        assertEquals(devClient + route, MainActivity.getWebViewUrl(tap, prefs, devClient));
        assertEquals(client + route, MainActivity.getWebViewUrl(new Intent(Intent.ACTION_VIEW, link), prefs, client));
    }

    @Test
    public void newsLinkUsesClientOriginWithoutStoryId() {
        String route = "/@alice/alice.example/news?before=123";
        String link = "https://moera.page" + route;

        assertEquals(client + route, MainActivity.getWebViewUrl(new Intent().setData(Uri.parse(link)), prefs, client));
        assertEquals(client + route, MainActivity.getWebViewUrl(new Intent().putExtra("url", link), prefs, client));
    }

    @Test
    public void restoresLinkSavedByAnEarlierVersionOnTheSelectedClient() {
        String route = "/@alice/alice.example/news?back=https://web.moera.org/";
        prefs.edit().putString(Preferences.CURRENT_URL, "https://moera.page" + route).apply();

        assertEquals(devClient + route, MainActivity.getWebViewUrl(new Intent(Intent.ACTION_MAIN), prefs, devClient));
    }

}
