package com.adalfonso.chill.media;

import android.content.ComponentName;
import android.content.Context;
import android.os.PowerManager;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;

/**
 * Keeps the web page's music playing when the app is not on screen. Android soon cuts off an app
 * in the background unless it runs a "foreground service", one the user can see in a
 * notification. media3 turns {@link ChillMediaService} into one by itself while its player says
 * it is playing, but only once something has connected to the service. With no car attached
 * nothing does, so this connects the app to its own service when the page starts playing.
 *
 * <p>It also keeps the processor awake while the page plays. Android does that only while sound is
 * coming out, so with the screen off the phone could fall asleep between two tracks, before the
 * page has started the next one.
 *
 * <p>Used by {@link MediaBridgePlugin}, on the main thread only, for as long as the page exists.
 */
@UnstableApi
final class WebPlaybackKeeper {

  /**
   * How long one report from the page keeps the processor awake. The page reports every 15 seconds
   * while playing, so this only runs out when it has crashed or stalled for good, and then stops
   * it from draining the battery.
   */
  private static final long WAKE_LOCK_TIMEOUT_MS = 5 * 60_000;

  private final Context context;
  private final MediaBridgeHub hub;
  private final PowerManager.WakeLock wakeLock;
  // Kept in a field so the listener removed is the same object as the one added
  private final MediaBridgeHub.StateListener hubListener = this::onStateChanged;
  /** The connection to the service, finished or still being made; null when there is none. */
  private ListenableFuture<MediaController> connection;

  /**
   * Starts watching the page's reports.
   *
   * @param context any context; only its application context is kept
   * @param hub where the page's reports arrive
   */
  WebPlaybackKeeper(Context context, MediaBridgeHub hub) {
    this.context = context.getApplicationContext();
    this.hub = hub;
    wakeLock =
        this.context
            .getSystemService(PowerManager.class)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chill:web-playback");
    // Each report renews the one lock, so a single release must be enough to let go of it. It
    // also makes releasing a lock that is not held, or that ran out, do nothing
    wakeLock.setReferenceCounted(false);
    hub.addStateListener(hubListener);
  }

  /** Stops watching, lets the processor sleep and disconnects; the page is gone. */
  void release() {
    hub.removeStateListener(hubListener);
    wakeLock.release();

    if (connection != null) {
      ListenableFuture<MediaController> closing = connection;

      connection = null;
      MediaController.releaseFuture(closing);
    }
  }

  /**
   * Whether the processor is being kept awake.
   *
   * @return true while the wake lock is held
   */
  boolean isKeepingAwake() {
    return wakeLock.isHeld();
  }

  /**
   * Reacts to a report from the page. A pause only lets the processor sleep: the connection stays,
   * and media3 itself decides when a paused service stops being a foreground one.
   */
  private void onStateChanged() {
    if (!isPlayingHere(hub.state())) {
      wakeLock.release();

      return;
    }

    wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);

    if (connection == null) {
      connect();
    }
  }

  /**
   * Whether the page itself is playing. Playback on another device, which the phone only controls,
   * does not count.
   *
   * @param state the page's latest report
   * @return true when this phone is the one playing
   */
  private static boolean isPlayingHere(MirrorState state) {
    return state.isPlaying && state.hasTrack && !state.remote;
  }

  /**
   * Connects to the media service, which starts it if needed. A connection that fails or is later
   * lost is forgotten, so the page's next report tries again.
   */
  private void connect() {
    // Name the service to connect to
    SessionToken token =
        new SessionToken(context, new ComponentName(context, ChillMediaService.class));
    // Start connecting; this finishes later
    ListenableFuture<MediaController> attempt =
        new MediaController.Builder(context, token)
            .setListener(
                new MediaController.Listener() {
                  /**
                   * Forgets a lost connection.
                   *
                   * @param controller the connection that was lost
                   */
                  @Override
                  public void onDisconnected(MediaController controller) {
                    connection = null;
                  }
                })
            .buildAsync();

    // Remember the attempt right away, so a report that arrives meanwhile does not start another
    connection = attempt;

    // Clear it again if it fails
    Futures.addCallback(
        attempt,
        new FutureCallback<MediaController>() {
          /**
           * Does nothing: being connected is all that is needed.
           *
           * @param controller the finished connection
           */
          @Override
          public void onSuccess(MediaController controller) {}

          /**
           * Forgets an attempt that failed.
           *
           * @param cause why it failed
           */
          @Override
          public void onFailure(Throwable cause) {
            // A cancelled attempt may already have been replaced by a newer one
            if (connection == attempt) {
              connection = null;
            }
          }
        },
        MoreExecutors.directExecutor());
  }
}
