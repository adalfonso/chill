package com.adalfonso.chill.media;

import static com.adalfonso.chill.media.TestSupport.onMain;
import static com.adalfonso.chill.media.TestSupport.waitUntil;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import android.content.ComponentName;
import android.content.Context;
import android.webkit.CookieManager;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.LibraryResult;
import androidx.media3.session.MediaBrowser;
import androidx.media3.session.MediaLibraryService.LibraryParams;
import androidx.media3.session.SessionToken;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.adalfonso.chill.R;
import com.adalfonso.chill.media.auth.HttpTransport;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import com.adalfonso.chill.media.auth.WebViewCookieJar;
import com.adalfonso.chill.media.library.LibraryTree;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Drives the real media service through a real media3 controller, the way
 * Android Auto does: connect, read the session, send transport commands.
 *
 * <p>The test runs in the app's own process, so the controller is allowed by
 * {@link CallerAllowlist} and shares the {@link MediaBridgeHub} with the
 * service.
 */
@UnstableApi
@RunWith(AndroidJUnit4.class)
public class ChillMediaServiceTest {

  private final Context context = ApplicationProvider.getApplicationContext();
  private final MediaBridgeHub hub = MediaBridgeHub.instance();
  private final CopyOnWriteArrayList<MirrorCommand> commands = new CopyOnWriteArrayList<>();
  private MediaBrowser browser;

  private final ServerConfig server = ServerConfig.fromCapacitor(context);

  @Before
  public void setUp() {
    hub.clear();
    hub.setCommandSink(commands::add);
  }

  @After
  public void tearDown() throws Exception {
    if (browser != null) {
      onMain(() -> browser.release());
    }

    hub.teardown();
    setCookie("test_refresh_token=; Path=/auth/refresh; Secure; Max-Age=0");
  }

  private void connect() throws Exception {
    connect(new AtomicInteger());
  }

  /**
   * Connect a media3 browser to the service.
   *
   * @param listChanges counts the "reload the browse list" notifications the browser receives
   */
  private void connect(AtomicInteger listChanges) throws Exception {
    SessionToken token = new SessionToken(context, new ComponentName(context, ChillMediaService.class));
    MediaBrowser.Listener listener =
        new MediaBrowser.Listener() {
          @Override
          public void onChildrenChanged(
              MediaBrowser b, String parentId, int itemCount, LibraryParams params) {
            listChanges.incrementAndGet();
          }
        };

    ListenableFuture<MediaBrowser> future =
        onMain(() -> new MediaBrowser.Builder(context, token).setListener(listener).buildAsync());
    browser = future.get(15, TimeUnit.SECONDS);
  }

  private static MirrorState playingTrack() {
    return new MirrorState.Builder()
        .track("7", "Test Song", "Test Artist", "Test Album", 200_000)
        .playback(true, false, 10_000)
        .queue(true, true)
        .build();
  }

  @Test
  public void the_browse_root_lists_shuffle_playlists_albums_and_artists() throws Exception {
    // A stand-in refresh cookie under its own name, so a real login is left alone
    setCookie("test_refresh_token=1; Path=/auth/refresh; Secure");
    connect();

    LibraryResult<MediaItem> root = onMain(() -> browser.getLibraryRoot(null)).get(10, TimeUnit.SECONDS);
    assertEquals(LibraryResult.RESULT_SUCCESS, root.resultCode);

    LibraryResult<ImmutableList<MediaItem>> children =
        onMain(() -> browser.getChildren(root.value.mediaId, 0, 10, null)).get(10, TimeUnit.SECONDS);

    assertEquals(
        java.util.List.of(
            context.getString(R.string.car_shuffle_all),
            context.getString(R.string.car_playlists),
            context.getString(R.string.car_albums),
            context.getString(R.string.car_artists)),
        children.value.stream()
            .map(item -> item.mediaMetadata.title.toString())
            .collect(java.util.stream.Collectors.toList()));
  }

  @Test
  public void the_browse_root_can_be_read_in_pages() throws Exception {
    setCookie("test_refresh_token=1; Path=/auth/refresh; Secure");
    connect();

    // More entries than asked for would make media3 throw and take the app down
    assertEquals(3, rootPage(0, 3).size());
    assertEquals(1, rootPage(1, 3).size());
    assertEquals(0, rootPage(2, 3).size());
  }

  /** Reads one page of the top of the browse tree. */
  private ImmutableList<MediaItem> rootPage(int page, int size) throws Exception {
    return onMain(() -> browser.getChildren(LibraryTree.ROOT, page, size, null))
        .get(10, TimeUnit.SECONDS)
        .value;
  }

  @Test
  public void a_signed_out_car_sees_only_the_sign_in_message() throws Exception {
    // Skipped rather than signing a real user out
    assumeFalse(
        new SessionAuth(new WebViewCookieJar(), new HttpTransport(), server).hasLogin());
    connect();

    LibraryResult<ImmutableList<MediaItem>> children =
        onMain(() -> browser.getChildren(LibraryTree.ROOT, 0, 10, null)).get(10, TimeUnit.SECONDS);

    assertEquals(1, children.value.size());
    assertEquals(
        context.getString(R.string.car_sign_in_on_phone),
        children.value.get(0).mediaMetadata.title.toString());
  }

  /** Puts a cookie in the WebView's jar, or expires one. */
  private void setCookie(String cookie) throws Exception {
    onMain(() -> CookieManager.getInstance().setCookie(server.refreshUrl(), cookie));
  }

  @Test
  public void a_pushed_track_shows_in_the_session() throws Exception {
    hub.publish(playingTrack());
    connect();

    waitUntil(() -> browser.getCurrentMediaItem() != null);

    assertEquals("Test Song", onMain(() -> browser.getMediaMetadata().title.toString()));
    assertEquals("Test Artist", onMain(() -> browser.getMediaMetadata().artist.toString()));
    assertTrue(onMain(() -> browser.isPlaying()));
    assertEquals(200_000L, (long) onMain(() -> browser.getDuration()));
  }

  @Test
  public void malformed_art_is_ignored_and_does_not_crash_the_session() throws Exception {
    hub.publish(
        new MirrorState.Builder()
            .track("7", "Test Song", "Test Artist", "Test Album", 200_000)
            .art("!!! not base64 !!!")
            .playback(true, false, 0)
            .build());
    connect();

    waitUntil(() -> browser.getCurrentMediaItem() != null);

    assertEquals("Test Song", onMain(() -> browser.getMediaMetadata().title.toString()));
  }

  @Test
  public void valid_art_reaches_the_session_metadata() throws Exception {
    hub.publish(
        new MirrorState.Builder()
            .track("7", "Test Song", "Test Artist", "Test Album", 200_000)
            .art("QUJDRA==")
            .playback(true, false, 0)
            .build());
    connect();

    waitUntil(() -> browser.getCurrentMediaItem() != null);

    assertNotNull(onMain(() -> browser.getMediaMetadata().artworkData));
  }

  @Test
  public void position_advances_while_playing_and_holds_while_paused() throws Exception {
    hub.publish(playingTrack());
    connect();
    waitUntil(() -> browser.getCurrentMediaItem() != null);

    long first = onMain(() -> browser.getCurrentPosition());
    Thread.sleep(1_200);
    long second = onMain(() -> browser.getCurrentPosition());

    assertTrue("position should advance while playing", second > first);

    hub.publish(new MirrorState.Builder().track("7", "Test Song", "Test Artist", "Test Album", 200_000)
        .playback(false, false, 50_000).build());
    waitUntil(() -> !browser.isPlaying());
    long paused_a = onMain(() -> browser.getCurrentPosition());
    Thread.sleep(1_000);
    long paused_b = onMain(() -> browser.getCurrentPosition());

    assertEquals(paused_a, paused_b);
  }

  @Test
  public void pause_from_the_car_goes_to_the_webview_and_does_not_change_state() throws Exception {
    hub.publish(playingTrack());
    connect();
    waitUntil(() -> browser.getCurrentMediaItem() != null);

    onMain(() -> browser.pause());
    waitUntil(() -> !commands.isEmpty());

    assertEquals(MirrorCommand.Action.PAUSE, commands.get(0).action());
    // The WebView is the source of truth: until it pushes, the car still says playing
    Thread.sleep(300);
    assertTrue(onMain(() -> browser.isPlaying()));
  }

  @Test
  public void next_and_a_seek_from_the_car_become_commands() throws Exception {
    hub.publish(playingTrack());
    connect();
    waitUntil(() -> browser.getCurrentMediaItem() != null);

    onMain(() -> browser.seekToNext());
    waitUntil(() -> commands.size() >= 1);
    assertEquals(MirrorCommand.Action.NEXT, commands.get(0).action());

    onMain(() -> browser.seekTo(30_000));
    waitUntil(() -> commands.size() >= 2);
    assertEquals(MirrorCommand.Action.SEEK, commands.get(1).action());
    assertEquals(30.0, commands.get(1).positionSeconds(), 0.001);
  }

  @Test
  public void previous_item_from_the_car_becomes_a_previous_command() throws Exception {
    hub.publish(playingTrack());
    connect();
    waitUntil(() -> browser.getCurrentMediaItem() != null);

    onMain(() -> browser.seekToPreviousMediaItem());
    waitUntil(() -> !commands.isEmpty());

    assertEquals(MirrorCommand.Action.PREVIOUS, commands.get(0).action());
  }

  @Test
  public void previous_after_the_first_seconds_restarts_the_track_instead() throws Exception {
    // The default controller rule: past a few seconds in, previous restarts the
    // current track. The mirror must turn that into a seek, not a track change.
    hub.publish(playingTrack());
    connect();
    waitUntil(() -> browser.getCurrentMediaItem() != null);

    onMain(() -> browser.seekToPrevious());
    waitUntil(() -> !commands.isEmpty());

    assertEquals(MirrorCommand.Action.SEEK, commands.get(0).action());
    assertEquals(0.0, commands.get(0).positionSeconds(), 0.001);
  }

  @Test
  public void remote_control_shows_no_current_item_even_with_a_local_track() throws Exception {
    hub.publish(
        new MirrorState.Builder()
            .track("7", "Remote Song", "A", "B", 100_000)
            .playback(true, false, 0)
            .remote(true)
            .build());
    connect();

    assertNull(onMain(() -> browser.getCurrentMediaItem()));
  }

  @Test
  public void the_car_may_choose_something_to_play_while_nothing_is_playing() throws Exception {
    connect();

    assertTrue(onMain(() -> browser.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM)));
    assertTrue(onMain(() -> browser.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)));
    assertTrue(onMain(() -> browser.isCommandAvailable(Player.COMMAND_PREPARE)));
  }

  @Test
  public void a_stalled_stream_is_reported_as_buffering() throws Exception {
    hub.publish(
        new MirrorState.Builder()
            .track("7", "Song", "A", "B", 100_000)
            .playback(true, true, 5_000)
            .build());
    connect();
    waitUntil(() -> browser.getCurrentMediaItem() != null);

    assertEquals(Player.STATE_BUFFERING, (int) onMain(() -> browser.getPlaybackState()));
  }

  @Test
  public void a_single_track_queue_reports_next_and_previous_unavailable() throws Exception {
    hub.publish(
        new MirrorState.Builder()
            .track("7", "Only", "A", "B", 100_000)
            .playback(true, false, 0)
            .queue(false, false)
            .build());
    connect();
    waitUntil(() -> browser.getCurrentMediaItem() != null);

    assertFalse(onMain(() -> browser.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT)));
    assertFalse(onMain(() -> browser.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS)));
    assertTrue(onMain(() -> browser.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)));
  }

  @Test
  public void clearing_the_state_drops_the_track_from_the_session() throws Exception {
    hub.publish(playingTrack());
    connect();
    waitUntil(() -> browser.getCurrentMediaItem() != null);

    hub.clear();
    waitUntil(() -> browser.getCurrentMediaItem() == null);

    assertNull(onMain(() -> browser.getCurrentMediaItem()));
  }

  @Test
  public void teardown_drops_the_track_and_later_commands() throws Exception {
    hub.publish(playingTrack());
    connect();
    waitUntil(() -> browser.getCurrentMediaItem() != null);

    hub.teardown();
    waitUntil(() -> browser.getCurrentMediaItem() == null);

    assertFalse(hub.sendCommand(MirrorCommand.of(MirrorCommand.Action.PLAY)));
    assertNull(onMain(() -> browser.getCurrentMediaItem()));
  }
}
