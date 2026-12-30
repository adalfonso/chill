package com.adalfonso.chill.media.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import android.net.Uri;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSpec;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.adalfonso.chill.media.auth.CookieJar;
import com.adalfonso.chill.media.auth.Reply;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import java.io.IOException;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Checks which requests the native player signs with the user's login. */
@UnstableApi
@RunWith(AndroidJUnit4.class)
public class NativePlayerFactoryTest {

  private static final ServerConfig SERVER = new ServerConfig("https://chill.test");

  private final SessionAuth auth =
      new SessionAuth(
          new CookieJar() {
            @Override
            public String cookies(String url) {
              return "access_token=secret";
            }

            @Override
            public void store(String url, String setCookie) {}
          },
          (method, url, headers) -> new Reply(500, new byte[0], List.of()),
          SERVER);

  @Test
  public void a_stream_from_the_server_carries_the_login() throws Exception {
    DataSpec signed =
        NativePlayerFactory.withLogin(spec(SERVER.url("/api/v1/media/1/load")), auth, SERVER);

    assertEquals("access_token=secret", signed.httpRequestHeaders.get("Cookie"));
  }

  @Test
  public void a_stream_from_anywhere_else_is_refused() {
    assertThrows(
        IOException.class,
        () -> NativePlayerFactory.withLogin(spec("https://evil.test/song.mp3"), auth, SERVER));
  }

  private static DataSpec spec(String url) {
    return new DataSpec(Uri.parse(url));
  }
}
