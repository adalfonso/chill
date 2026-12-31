package com.adalfonso.chill.media;

import static com.adalfonso.chill.media.TestSupport.onMain;
import static com.adalfonso.chill.media.TestSupport.waitUntil;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import android.content.ComponentName;
import android.content.Context;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaControllerCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.webkit.CookieManager;
import androidx.media3.common.util.UnstableApi;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.adalfonso.chill.R;
import com.adalfonso.chill.media.auth.HttpTransport;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import com.adalfonso.chill.media.auth.WebViewCookieJar;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Reads the media session the way Android Auto does: through the older
 * {@code MediaSessionCompat} view, not the media3 controller.
 *
 * <p>Android Auto draws its progress bar from the legacy metadata duration and
 * the legacy playback state's position, speed, and update time, so those are
 * what these tests check.
 */
@UnstableApi
@RunWith(AndroidJUnit4.class)
public class LegacySessionViewTest {

  /** A stand-in login under its own name, so a real one is left alone. */
  private static final String TEST_LOGIN = "test_refresh_token=1; Path=/auth/refresh; Secure";

  private static final String NO_TEST_LOGIN =
      "test_refresh_token=; Path=/auth/refresh; Secure; Max-Age=0";

  private final Context context = ApplicationProvider.getApplicationContext();
  private final MediaBridgeHub hub = MediaBridgeHub.instance();
  private MediaBrowserCompat browser;
  private MediaControllerCompat controller;
  private final CopyOnWriteArrayList<MirrorCommand> commands = new CopyOnWriteArrayList<>();

  @Before
  public void setUp() {
    hub.clear();
    hub.setCommandSink(commands::add);
  }

  @After
  public void tearDown() {
    if (browser != null) {
      onMain(() -> browser.disconnect());
    }

    hub.teardown();
    setCookie(NO_TEST_LOGIN);
  }

  private static MirrorState track(boolean playing, long positionMs) {
    return new MirrorState.Builder()
        .track("7", "Test Song", "Test Artist", "Test Album", 200_000)
        .playback(playing, false, positionMs)
        .queue(true, true)
        .build();
  }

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
                          try {
                            controller = new MediaControllerCompat(context, browser.getSessionToken());
                          } catch (Exception e) {
                            throw new RuntimeException(e);
                          }

                          connected.countDown();
                        }
                      },
                      null);
              browser.connect();
            });

    assertTrue("legacy browser should connect", connected.await(15, TimeUnit.SECONDS));
  }

  /** Puts a cookie in the WebView's jar, or expires one. */
  private void setCookie(String cookie) {
    String url = ServerConfig.fromCapacitor(context).refreshUrl();

    onMain(() -> CookieManager.getInstance().setCookie(url, cookie));
  }

  /** Skips the test when the device has a real login, rather than signing that user out. */
  private void assumeSignedOut() {
    assumeFalse(
        new SessionAuth(
                new WebViewCookieJar(), new HttpTransport(), ServerConfig.fromCapacitor(context))
            .hasLogin());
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
                            .map(item -> item.getDescription().getTitle().toString())
                            .toList());
                  }
                }));

    return menus;
  }

  private List<String> signInMessage() {
    return List.of(context.getString(R.string.car_sign_in_on_phone));
  }

  private List<String> fullMenu() {
    return List.of(
        context.getString(R.string.car_shuffle_all),
        context.getString(R.string.car_playlists),
        context.getString(R.string.car_albums),
        context.getString(R.string.car_artists));
  }

  private PlaybackStateCompat state() {
    return controller.getPlaybackState();
  }

  @Test
  public void metadata_carries_the_track_duration_the_progress_bar_needs() throws Exception {
    hub.publish(track(true, 10_000));
    connect();
    waitUntil(() -> controller.getMetadata() != null);

    MediaMetadataCompat metadata = controller.getMetadata();

    assertEquals("Test Song", metadata.getString(MediaMetadataCompat.METADATA_KEY_TITLE));
    assertEquals(200_000L, metadata.getLong(MediaMetadataCompat.METADATA_KEY_DURATION));
  }

  @Test
  public void playback_state_reports_a_moving_position_and_seek_support() throws Exception {
    hub.publish(track(true, 10_000));
    connect();
    waitUntil(() -> state() != null && state().getState() == PlaybackStateCompat.STATE_PLAYING);

    PlaybackStateCompat s = state();

    assertEquals(1.0f, s.getPlaybackSpeed(), 0.001f);
    assertTrue("position should start near the pushed 10s", Math.abs(s.getPosition() - 10_000) < 2_000);
    assertTrue("seek should be offered", (s.getActions() & PlaybackStateCompat.ACTION_SEEK_TO) != 0);
    assertTrue("update time should be set", s.getLastPositionUpdateTime() > 0);
  }

  @Test
  public void a_seek_on_the_phone_updates_the_legacy_position() throws Exception {
    hub.publish(track(true, 10_000));
    connect();
    waitUntil(() -> state() != null && state().getState() == PlaybackStateCompat.STATE_PLAYING);

    // The WebView pushes a new position after the phone's scrubber is dragged
    hub.publish(track(true, 150_000));
    waitUntil(() -> state() != null && Math.abs(state().getPosition() - 150_000) < 3_000);

    assertTrue(Math.abs(state().getPosition() - 150_000) < 3_000);
  }

  @Test
  public void pause_freezes_the_legacy_position() throws Exception {
    hub.publish(track(true, 10_000));
    connect();
    waitUntil(() -> state() != null && state().getState() == PlaybackStateCompat.STATE_PLAYING);

    hub.publish(track(false, 60_000));
    waitUntil(() -> state() != null && state().getState() == PlaybackStateCompat.STATE_PAUSED);

    assertEquals(0.0f, state().getPlaybackSpeed(), 0.001f);
    assertTrue(Math.abs(state().getPosition() - 60_000) < 1_500);
  }

  @Test
  public void legacy_transport_controls_reach_the_web_player() throws Exception {
    // Android Auto presses buttons through this older API, so each must become a command
    hub.publish(track(true, 10_000));
    connect();
    waitUntil(() -> state() != null && state().getState() == PlaybackStateCompat.STATE_PLAYING);

    controller.getTransportControls().pause();
    waitUntil(() -> commands.size() >= 1);
    assertEquals(MirrorCommand.Action.PAUSE, commands.get(0).action());

    controller.getTransportControls().skipToNext();
    waitUntil(() -> commands.size() >= 2);
    assertEquals(MirrorCommand.Action.NEXT, commands.get(1).action());

    controller.getTransportControls().seekTo(30_000);
    waitUntil(() -> commands.size() >= 3);
    assertEquals(MirrorCommand.Action.SEEK, commands.get(2).action());
    assertEquals(30.0, commands.get(2).positionSeconds(), 0.001);
  }

  @Test
  public void choosing_a_list_while_signed_out_tells_the_car_why() throws Exception {
    assumeSignedOut();
    connect();

    // The error is not fatal, so it is cleared straight after; every update has to be recorded
    CopyOnWriteArrayList<String> errors = new CopyOnWriteArrayList<>();
    onMain(
        () ->
            controller.registerCallback(
                new MediaControllerCompat.Callback() {
                  @Override
                  public void onPlaybackStateChanged(PlaybackStateCompat state) {
                    if (state.getErrorMessage() != null) {
                      errors.add(state.getErrorMessage().toString());
                    }
                  }
                }));

    controller.getTransportControls().playFromMediaId("album:1", null);
    waitUntil(() -> !errors.isEmpty());

    assertEquals(context.getString(R.string.car_sign_in_on_phone), errors.get(0));
  }

  @Test
  public void signing_in_replaces_the_message_with_the_menu_once() throws Exception {
    assumeSignedOut();
    connect();
    CopyOnWriteArrayList<List<String>> menus = openMenu();
    waitUntil(() -> menus.size() == 1);

    // Still signed out, so a report from the page changes nothing
    hub.publish(track(false, 0));
    Thread.sleep(500);
    assertEquals(List.of(signInMessage()), menus);

    setCookie(TEST_LOGIN);
    hub.publish(track(false, 0));
    waitUntil(() -> menus.size() == 2);

    // Later reports do not load it again
    hub.publish(track(true, 0));
    Thread.sleep(500);
    assertEquals(List.of(signInMessage(), fullMenu()), menus);
  }

  @Test
  public void signing_out_replaces_the_menu_with_the_message() throws Exception {
    assumeSignedOut();
    setCookie(TEST_LOGIN);
    connect();
    CopyOnWriteArrayList<List<String>> menus = openMenu();
    waitUntil(() -> menus.size() == 1);

    setCookie(NO_TEST_LOGIN);
    hub.markSignedOut();
    waitUntil(() -> menus.size() == 2);

    assertEquals(List.of(fullMenu(), signInMessage()), menus);
  }

  @Test
  public void legacy_play_reaches_the_web_player_while_paused() throws Exception {
    hub.publish(track(false, 10_000));
    connect();
    waitUntil(() -> state() != null && state().getState() == PlaybackStateCompat.STATE_PAUSED);

    controller.getTransportControls().play();
    waitUntil(() -> commands.size() >= 1);

    assertEquals(MirrorCommand.Action.PLAY, commands.get(0).action());
  }
}
