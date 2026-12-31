package com.adalfonso.chill.media;

import static com.adalfonso.chill.media.TestSupport.onMain;
import static com.adalfonso.chill.media.TestSupport.waitUntil;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaControllerCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.webkit.CookieManager;
import androidx.media3.common.util.UnstableApi;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.adalfonso.chill.R;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.playback.QueueSnapshot;
import com.adalfonso.chill.media.playback.QueueStore;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Plays music through the whole service the way Android Auto does, signed in to a stand-in server
 * on the phone itself. The real server is never asked, and neither the real login nor the real
 * saved queue is lost: cookies are set for localhost only, and the queue is put back afterwards.
 */
@UnstableApi
@RunWith(AndroidJUnit4.class)
public class CarPlaybackTest {

  private static final List<String> TRACKS =
      List.of(
          "{\"id\":1,\"title\":\"One\"}",
          "{\"id\":2,\"title\":\"Two\"}",
          "{\"id\":3,\"title\":\"Three\"}");

  private final Context context = ApplicationProvider.getApplicationContext();
  private final Intent service = new Intent(context, ChillMediaService.class);
  private final MediaBridgeHub hub = MediaBridgeHub.instance();
  private final QueueStore store = QueueStore.forApp(context);
  private final CopyOnWriteArrayList<MirrorCommand> commands = new CopyOnWriteArrayList<>();
  private final CopyOnWriteArrayList<String> requests = new CopyOnWriteArrayList<>();
  private volatile boolean loginEnded;
  private Optional<QueueSnapshot> realQueue = Optional.empty();
  private ServerSocket socket;
  private ServerConfig server;
  private MediaBrowserCompat browser;
  private MediaControllerCompat controller;

  @Before
  public void setUp() throws Exception {
    // A service left over from another test would still be using the real server
    context.stopService(service);
    waitUntil(this::serviceGone);

    realQueue = store.load();
    store.delete();
    socket = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
    server = new ServerConfig("http://localhost:" + socket.getLocalPort());
    new Thread(this::serve).start();
    ChillMediaService.serverForTests = server;
    setLogin("1");
    hub.clear();
    hub.setCommandSink(commands::add);
  }

  @After
  public void tearDown() throws Exception {
    try {
      // Signing out empties the player, so it cannot save over the queue put back below
      setLogin("; Max-Age=0");
      hub.markSignedOut();

      if (controller != null) {
        waitUntil(() -> controller.getQueue() == null || controller.getQueue().isEmpty());
      }

      waitUntil(() -> store.load().isEmpty());

      if (browser != null) {
        onMain(() -> browser.disconnect());
      }

      context.stopService(service);
      waitUntil(this::serviceGone);
    } finally {
      ChillMediaService.serverForTests = null;
      hub.teardown();
      socket.close();

      if (realQueue.isPresent()) {
        store.save(realQueue.get());
      }
    }
  }

  @Test
  public void choosing_a_track_in_the_car_plays_its_album_from_there() throws Exception {
    connect();

    controller.getTransportControls().playFromMediaId("album:7/track:2", null);
    awaitPlaying();

    assertEquals(List.of("One", "Two", "Three"), queueTitles());
    assertEquals("Two", currentTitle());
    assertTrue(
        requests.toString(),
        requests.stream()
            .anyMatch(path -> path.contains("track.get?") && path.contains("\"album_id\":7")));
    assertTrue(requests.toString(), requests.contains("/api/v1/media/2/load"));
    assertEquals(MirrorCommand.Action.PAUSE, commands.get(0).action());
  }

  @Test
  public void pressing_play_with_nothing_loaded_resumes_the_saved_queue() throws Exception {
    store.save(new QueueSnapshot(TRACKS, 2, 20_000, false, List.of()));
    connect();

    controller.getTransportControls().play();
    awaitPlaying();

    assertEquals(List.of("One", "Two", "Three"), queueTitles());
    assertEquals("Three", currentTitle());
    assertTrue(controller.getPlaybackState().getPosition() >= 20_000);
  }

  @Test
  public void a_login_ended_by_the_server_replaces_the_menu_until_the_next_sign_in()
      throws Exception {
    connect();
    CopyOnWriteArrayList<List<String>> menus = openMenu();
    waitUntil(() -> menus.size() == 1);

    // The server refuses the login, but its cookie stays on the phone
    loginEnded = true;
    hub.markSignedOut();
    waitUntil(() -> menus.size() == 2);

    loginEnded = false;
    setLogin("2");
    hub.markSignedIn();
    hub.publish(MirrorState.EMPTY);
    waitUntil(() -> menus.size() == 3);

    assertEquals(4, menus.get(0).size());
    assertEquals(List.of(context.getString(R.string.car_sign_in_on_phone)), menus.get(1));
    assertEquals(menus.get(0), menus.get(2));
  }

  /**
   * Opens the top of the browse tree and keeps watching it, as Android Auto does.
   *
   * @return the titles shown, one list added each time the menu is loaded
   */
  private CopyOnWriteArrayList<List<String>> openMenu() {
    CopyOnWriteArrayList<List<String>> menus = new CopyOnWriteArrayList<>();

    onMain(
        () ->
            browser.subscribe(
                browser.getRoot(),
                new MediaBrowserCompat.SubscriptionCallback() {
                  @Override
                  public void onChildrenLoaded(
                      String parentId, List<MediaBrowserCompat.MediaItem> children) {
                    menus.add(
                        children.stream()
                            .map(item -> String.valueOf(item.getDescription().getTitle()))
                            .toList());
                  }
                }));

    return menus;
  }

  /** Connects through the older media interface, which is the one Android Auto uses. */
  private void connect() throws Exception {
    CountDownLatch connected = new CountDownLatch(1);

    onMain(
        () -> {
          browser =
              new MediaBrowserCompat(
                  context,
                  new ComponentName(context, ChillMediaService.class),
                  new MediaBrowserCompat.ConnectionCallback() {
                    @Override
                    public void onConnected() {
                      controller = new MediaControllerCompat(context, browser.getSessionToken());
                      connected.countDown();
                    }
                  },
                  null);
          browser.connect();
        });

    assertTrue("legacy browser should connect", connected.await(15, TimeUnit.SECONDS));
  }

  /** Waits for music, and says how far things got when none comes. */
  private void awaitPlaying() throws Exception {
    try {
      waitUntil(this::playing);
    } catch (AssertionError e) {
      throw new AssertionError(
          "not playing: " + controller.getPlaybackState() + ", server was asked " + requests, e);
    }
  }

  private boolean playing() {
    PlaybackStateCompat state = controller.getPlaybackState();

    return state != null
        && state.getState() == PlaybackStateCompat.STATE_PLAYING
        && controller.getQueue() != null
        && controller.getMetadata() != null;
  }

  private List<String> queueTitles() {
    return controller.getQueue().stream()
        .map(item -> String.valueOf(item.getDescription().getTitle()))
        .toList();
  }

  private String currentTitle() {
    return controller.getMetadata().getString(MediaMetadataCompat.METADATA_KEY_TITLE);
  }

  /**
   * Puts a stand-in login in the WebView's jar, for the stand-in server only.
   *
   * @param value the cookies' value, or an attribute that expires them
   */
  private void setLogin(String value) {
    onMain(
        () -> {
          CookieManager jar = CookieManager.getInstance();
          jar.setCookie(server.baseUrl(), "test_access_token=" + value + "; Path=/");
          jar.setCookie(
              server.refreshUrl(),
              "test_refresh_token=" + value + "; Path=" + ServerConfig.REFRESH_PATH);
        });
  }

  /** Whether the service has fully stopped. Android still answers this for an app's own services. */
  private boolean serviceGone() {
    return context.getSystemService(ActivityManager.class).getRunningServices(100).stream()
        .noneMatch(running -> running.service.equals(service.getComponent()));
  }

  /** Answers requests until the test closes the server. */
  private void serve() {
    while (!socket.isClosed()) {
      try {
        Socket client = socket.accept();
        new Thread(() -> answer(client)).start();
      } catch (IOException e) {
        return;
      }
    }
  }

  /**
   * Answers one request: the three tracks for a library route, silence for a song, or a refusal
   * once the login has ended.
   *
   * @param client the connection to answer on
   */
  private void answer(Socket client) {
    try (client) {
      BufferedReader request =
          new BufferedReader(
              new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
      String first = request.readLine();

      if (first == null) {
        // The player opened a connection it turned out not to need
        return;
      }

      String line = request.readLine();
      while (line != null && !line.isEmpty()) {
        line = request.readLine();
      }

      String path = URLDecoder.decode(first.split(" ")[1], StandardCharsets.UTF_8);
      requests.add(path);

      byte[] body =
          path.endsWith("/load")
              ? silence()
              : ("{\"result\":{\"data\":[" + String.join(",", TRACKS) + "]}}")
                  .getBytes(StandardCharsets.UTF_8);
      String head =
          "HTTP/1.1 "
              + (loginEnded ? "401 Unauthorized" : "200 OK")
              + "\r\nContent-Length: "
              + body.length + "\r\nConnection: close\r\n\r\n";
      client.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
      client.getOutputStream().write(body);
    } catch (IOException e) {
      // The player hung up early; the test looks at what it did, not at this request
    }
  }

  /** A minute of silence as a WAV file: 8 kHz, one channel, 16 bits. */
  private static byte[] silence() {
    int size = 960_000;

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
}
