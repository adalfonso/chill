package com.adalfonso.chill.media.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSpec;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.adalfonso.chill.media.auth.CookieJar;
import com.adalfonso.chill.media.auth.Reply;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Checks which requests the native player signs with the login, and how long it waits for one. */
@UnstableApi
@RunWith(AndroidJUnit4.class)
public class NativePlayerFactoryTest {

  private static final ServerConfig SERVER = new ServerConfig("https://chill.test");
  /** Longer than the 8 seconds the library waits unless told otherwise. */
  private static final long CONVERSION_MS = 10_000;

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

  @Test
  public void a_song_that_is_slow_to_convert_plays_on_the_first_request() throws Exception {
    AtomicInteger requests = new AtomicInteger();
    CountDownLatch ready = new CountDownLatch(1);
    ExoPlayer[] player = new ExoPlayer[1];

    try (ServerSocket socket = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
      ServerConfig local = new ServerConfig("http://localhost:" + socket.getLocalPort());
      new Thread(() -> serveSlowly(socket, requests)).start();

      onMain(
          () -> {
            Context context = ApplicationProvider.getApplicationContext();
            player[0] = NativePlayerFactory.create(context, auth, local);
            player[0].addListener(
                new Player.Listener() {
                  @Override
                  public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_READY) {
                      ready.countDown();
                    }
                  }
                });
            player[0].setMediaItem(MediaItem.fromUri(local.url("/api/v1/media/1/load")));
            player[0].prepare();
          });

      assertTrue(ready.await(30, TimeUnit.SECONDS));
      assertEquals(1, requests.get());
    } finally {
      onMain(player[0]::release);
    }
  }

  /** Answers each request with a second of silence, {@link #CONVERSION_MS} after it arrives. */
  private static void serveSlowly(ServerSocket server, AtomicInteger requests) {
    while (!server.isClosed()) {
      try {
        Socket client = server.accept();
        requests.incrementAndGet();
        new Thread(() -> answerSlowly(client)).start();
      } catch (IOException e) {
        // The test closed the server
        return;
      }
    }
  }

  /** Reads one request, waits as long as a conversion would, then sends the sound. */
  private static void answerSlowly(Socket client) {
    try (client) {
      BufferedReader request =
          new BufferedReader(
              new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
      String line = request.readLine();
      while (line != null && !line.isEmpty()) {
        line = request.readLine();
      }

      Thread.sleep(CONVERSION_MS);

      byte[] sound = silence();
      String head =
          "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: "
              + sound.length
              + "\r\nConnection: close\r\n\r\n";
      client.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
      client.getOutputStream().write(sound);
    } catch (IOException | InterruptedException e) {
      // The player gave up on this request, which the request count shows
    }
  }

  /** One second of silence as a WAV file: 8 kHz, one channel, 16 bits. */
  private static byte[] silence() {
    int size = 16_000;

    return ByteBuffer.allocate(44 + size)
        .order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".getBytes(StandardCharsets.US_ASCII))
        .putInt(36 + size)
        .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
        .putInt(16)
        .putShort((short) 1)
        .putShort((short) 1)
        .putInt(8_000)
        .putInt(16_000)
        .putShort((short) 2)
        .putShort((short) 16)
        .put("data".getBytes(StandardCharsets.US_ASCII))
        .putInt(size)
        .array();
  }

  private static void onMain(Runnable runnable) {
    InstrumentationRegistry.getInstrumentation().runOnMainSync(runnable);
  }

  private static DataSpec spec(String url) {
    return new DataSpec(Uri.parse(url));
  }
}
