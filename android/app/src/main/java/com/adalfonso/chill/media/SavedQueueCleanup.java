package com.adalfonso.chill.media;

import com.adalfonso.chill.media.auth.SessionAuth;
import com.adalfonso.chill.media.playback.QueueStore;
import java.util.concurrent.Executor;

/**
 * Deletes the saved queue when the user signs out while {@link ChillMediaService} is not running,
 * which is usual away from the car. Otherwise the queue would wait on the phone and play for
 * whoever signs in next. While the service runs it does this itself, since its player holds the
 * queue too.
 */
final class SavedQueueCleanup {

  private final MediaBridgeHub hub;
  private final SessionAuth auth;
  private final QueueStore store;
  private final Executor background;

  /**
   * Builds the cleanup from what it needs to check and delete.
   *
   * @param hub knows whether the service is listening
   * @param auth used to find out whether the login is really gone
   * @param store where the queue is saved
   * @param background runs the check, which may wait for the server
   */
  SavedQueueCleanup(MediaBridgeHub hub, SessionAuth auth, QueueStore store, Executor background) {
    this.hub = hub;
    this.auth = auth;
    this.store = store;
    this.background = background;
  }

  /**
   * The web page landed on the login page. That happens after a sign-out, but also when only the
   * short-lived access cookie has expired, so the login is refreshed to find out which. The queue
   * is kept when the login is still good or the server cannot be reached.
   */
  void onLoginPage() {
    if (hub.hasSignOutListener()) {
      return;
    }

    background.execute(
        () -> {
          if (auth.refresh() == SessionAuth.Outcome.SIGNED_OUT) {
            store.delete();
          }
        });
  }
}
