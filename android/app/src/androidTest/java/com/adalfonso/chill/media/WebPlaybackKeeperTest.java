package com.adalfonso.chill.media;

import static com.adalfonso.chill.media.TestSupport.onMain;
import static com.adalfonso.chill.media.TestSupport.waitUntil;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.ActivityManager;
import android.content.Context;
import androidx.media3.common.util.UnstableApi;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Plays from the "page" with no car connected and checks that the real media service becomes a
 * foreground service, which is what keeps the app alive in the background.
 */
@UnstableApi
@RunWith(AndroidJUnit4.class)
public class WebPlaybackKeeperTest {

  /** Long enough for a change that should not happen to have happened. */
  private static final long SETTLE_MS = 1_000;

  private final Context context = ApplicationProvider.getApplicationContext();
  private final MediaBridgeHub hub = MediaBridgeHub.instance();
  private WebPlaybackKeeper keeper;

  @Before
  public void setUp() throws Exception {
    hub.teardown();
    // An earlier test may have left the service running, but not as a foreground one
    waitUntil(() -> !inForeground());
    keeper = onMain(() -> new WebPlaybackKeeper(context, hub));
  }

  @After
  public void tearDown() throws Exception {
    onMain(() -> keeper.release());
    hub.teardown();
  }

  @Test
  public void playing_with_no_car_runs_the_service_in_the_foreground() throws Exception {
    hub.publish(state("1", true, false, false));

    waitUntil(this::inForeground);
    assertTrue(onMain(keeper::isKeepingAwake));
  }

  @Test
  public void a_stalled_track_change_stays_in_the_foreground_and_awake() throws Exception {
    hub.publish(state("1", true, false, false));
    waitUntil(this::inForeground);

    hub.publish(state("2", true, true, false));
    Thread.sleep(SETTLE_MS);

    assertTrue(inForeground());
    assertTrue(onMain(keeper::isKeepingAwake));
  }

  @Test
  public void pausing_lets_the_phone_sleep() throws Exception {
    hub.publish(state("1", true, false, false));
    waitUntil(keeper::isKeepingAwake);

    hub.publish(state("1", false, false, false));

    waitUntil(() -> !keeper.isKeepingAwake());
  }

  @Test
  public void controlling_another_device_does_not_count_as_playing() throws Exception {
    hub.publish(state("1", true, false, true));
    Thread.sleep(SETTLE_MS);

    assertFalse(inForeground());
    assertFalse(onMain(keeper::isKeepingAwake));
  }

  @Test
  public void releasing_lets_the_phone_sleep_and_ignores_later_reports() throws Exception {
    hub.publish(state("1", true, false, false));
    waitUntil(keeper::isKeepingAwake);

    // On its own, without the hub being cleared, so only the release can explain the result
    onMain(() -> keeper.release());
    assertFalse(onMain(keeper::isKeepingAwake));

    hub.publish(state("2", true, false, false));
    Thread.sleep(SETTLE_MS);
    assertFalse(onMain(keeper::isKeepingAwake));
  }

  @Test
  public void losing_the_page_while_playing_ends_the_foreground_service() throws Exception {
    hub.publish(state("1", true, false, false));
    waitUntil(this::inForeground);

    // The same two steps, in the same order, as the plugin takes when the screen is destroyed
    onMain(() -> keeper.release());
    hub.teardown();

    waitUntil(() -> !inForeground());
    assertFalse(onMain(keeper::isKeepingAwake));
  }

  /**
   * A report from the page about a track in the middle of a queue.
   *
   * @param id the track's id
   * @param playing whether it is playing
   * @param buffering whether it is stalled
   * @param remote whether the phone is only controlling another device
   * @return the report
   */
  private static MirrorState state(
      String id, boolean playing, boolean buffering, boolean remote) {
    return new MirrorState.Builder()
        .track(id, "Song " + id, "Artist", "Album", 200_000)
        .playback(playing, buffering, 0)
        .queue(true, true)
        .remote(remote)
        .build();
  }

  /**
   * Whether Android has the media service running as a foreground service.
   *
   * @return true when it is running in the foreground
   */
  @SuppressWarnings("deprecation") // Still reports an app's own services
  private boolean inForeground() {
    return context
        .getSystemService(ActivityManager.class)
        .getRunningServices(Integer.MAX_VALUE)
        .stream()
        .filter(info -> info.service.getClassName().equals(ChillMediaService.class.getName()))
        .anyMatch(info -> info.foreground);
  }
}
