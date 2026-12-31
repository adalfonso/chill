package com.adalfonso.chill.media.playback;

import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONException;

/**
 * The native player and everything that keeps it useful: it saves the queue as it plays, can
 * make a saved one playable again, and recovers once from an expired login mid-stream. It must be
 * used on the main thread, where the player lives, except for {@link #items} and {@link
 * #playable}: those only build items, so any thread may call them.
 */
@UnstableApi
public final class NativePlayback {

  /** How often the position is saved while playing. */
  private static final long SAVE_EVERY_MS = 15_000;

  /** Where each item keeps the track exactly as the server sent it. */
  private static final String TRACK_JSON_KEY = "track_json";

  private final SessionAuth auth;
  private final QueueStore store;
  private final ServerConfig server;
  private final Runnable onStarted;
  private final ExoPlayer player;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService background = Executors.newSingleThreadExecutor();
  private final Runnable periodicSave = this::savePeriodically;
  private String retriedItem;

  /**
   * Starts looking after a player: from now on its queue is saved and refused streams are retried.
   *
   * @param player the player to look after
   * @param auth used to refresh the login when a stream is refused
   * @param server where the tracks are streamed from
   * @param store where the queue is saved
   * @param onStarted called each time playback begins
   */
  public NativePlayback(
      ExoPlayer player,
      SessionAuth auth,
      ServerConfig server,
      QueueStore store,
      Runnable onStarted) {
    this.player = player;
    this.auth = auth;
    this.server = server;
    this.store = store;
    this.onStarted = onStarted;
    player.addListener(new Watcher());
  }

  /**
   * The player being looked after.
   *
   * @return the player, for the media session to use
   */
  public ExoPlayer player() {
    return player;
  }

  /**
   * Turns a queue into something the media session can start.
   *
   * @param queue the tracks and where to start; every track must be readable
   * @return the playable items and where to start them
   */
  public MediaSession.MediaItemsWithStartPosition playable(QueueSnapshot queue) {
    return new MediaSession.MediaItemsWithStartPosition(
        items(queue.tracks()), queue.index(), queue.positionMs());
  }

  /**
   * Drops the queue for good, for when the user signs out. The player is emptied first so nothing
   * more can be saved, and the file is then deleted on the thread that does the saving, so the
   * delete runs after any save still waiting there. After {@link #release} that thread takes no
   * more work, so the file is deleted directly.
   */
  public void forget() {
    if (background.isShutdown()) {
      store.delete();

      return;
    }

    player.clearMediaItems();
    background.execute(store::delete);
  }

  /** Saves the queue one last time and frees the player. */
  public void release() {
    save();
    main.removeCallbacks(periodicSave);
    background.shutdown();
    player.release();
  }

  /**
   * Builds playable items from tracks as the server sent them. Each item streams from the load
   * endpoint and keeps its track's JSON untouched for saving.
   *
   * @param tracks track JSON strings
   * @return one item per readable track, in order
   */
  public List<MediaItem> items(List<String> tracks) {
    List<MediaItem> items = new ArrayList<>();

    for (String json : tracks) {
      try {
        items.add(item(json));
      } catch (JSONException e) {
        // A track that cannot be read is skipped rather than spoiling the queue
      }
    }

    return items;
  }

  /**
   * Builds the playable item for one track.
   *
   * @param json the track as sent
   * @return the item
   * @throws JSONException when the track cannot be read
   */
  private MediaItem item(String json) throws JSONException {
    TrackJson.Track track = TrackJson.parse(json);
    Bundle extras = new Bundle();
    extras.putString(TRACK_JSON_KEY, json);

    MediaMetadata.Builder metadata =
        new MediaMetadata.Builder()
            .setTitle(track.title())
            .setArtist(track.artist())
            .setAlbumTitle(track.album())
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setExtras(extras);

    if (track.artFilename() != null) {
      metadata.setArtworkUri(Uri.parse(server.coverUrl(track.artFilename())));
    }

    return new MediaItem.Builder()
        .setMediaId(String.valueOf(track.id()))
        .setUri(server.url("/api/v1/media/" + track.id() + "/load"))
        .setMediaMetadata(metadata.build())
        .build();
  }

  /** Saves the queue as it is now, off the main thread. */
  private void save() {
    int count = player.getMediaItemCount();

    if (count == 0) {
      return;
    }

    List<String> tracks = new ArrayList<>();

    for (int i = 0; i < count; i++) {
      Bundle extras = player.getMediaItemAt(i).mediaMetadata.extras;
      String json = extras == null ? null : extras.getString(TRACK_JSON_KEY);

      if (json != null) {
        tracks.add(json);
      }
    }

    if (tracks.size() != count) {
      return;
    }

    // A finished queue resumes from the top; saved at its end, resuming would play nothing
    boolean finished = player.getPlaybackState() == Player.STATE_ENDED;
    QueueSnapshot snapshot =
        new QueueSnapshot(
            tracks,
            finished ? 0 : player.getCurrentMediaItemIndex(),
            finished ? 0 : Math.max(0, player.getCurrentPosition()),
            false,
            List.of());

    background.execute(
        () -> {
          try {
            store.save(snapshot);
          } catch (IOException e) {
            // Losing one save only costs a little resume accuracy
          }
        });
  }

  /** Saves, then schedules the next save while playing. */
  private void savePeriodically() {
    save();

    if (player.isPlaying()) {
      main.postDelayed(periodicSave, SAVE_EVERY_MS);
    }
  }

  /**
   * Whether a stream was refused because the login expired.
   *
   * @param error what the player reported
   * @return true when the server answered 401
   */
  private static boolean isUnauthorized(PlaybackException error) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      if (cause instanceof HttpDataSource.InvalidResponseCodeException refused
          && refused.responseCode == 401) {
        return true;
      }
    }

    return false;
  }

  /**
   * Refreshes the login and starts the player again. After an error the player keeps its place, so
   * it carries on where it stopped, or with whatever was chosen while the login was refreshing.
   * Tried once per item, so a login that is really gone does not loop. Another try is allowed once
   * the item plays again, or when the refresh failed only temporarily.
   */
  private void recoverFromExpiredLogin() {
    MediaItem item = player.getCurrentMediaItem();

    if (item == null || item.mediaId.equals(retriedItem)) {
      return;
    }

    retriedItem = item.mediaId;

    background.execute(
        () -> {
          SessionAuth.Outcome outcome = auth.refresh();

          if (outcome == SessionAuth.Outcome.REFRESHED) {
            main.post(player::prepare);
          } else if (outcome == SessionAuth.Outcome.TRANSIENT_FAILURE) {
            main.post(() -> retriedItem = null);
          }
        });
  }

  /** Reacts to what the player does. */
  private final class Watcher implements Player.Listener {

    /**
     * Saves on pause; while playing, saves periodically.
     *
     * @param isPlaying whether audio is now playing
     */
    @Override
    public void onIsPlayingChanged(boolean isPlaying) {
      main.removeCallbacks(periodicSave);

      if (isPlaying) {
        retriedItem = null;
        onStarted.run();
        main.postDelayed(periodicSave, SAVE_EVERY_MS);
      } else {
        save();
      }
    }

    /**
     * Saves at each new track and allows it a login retry.
     *
     * @param mediaItem the new item, or null
     * @param reason why it changed
     */
    @Override
    public void onMediaItemTransition(MediaItem mediaItem, int reason) {
      retriedItem = null;
      save();
    }

    /**
     * Tries to recover when a stream is refused.
     *
     * @param error what went wrong
     */
    @Override
    public void onPlayerError(PlaybackException error) {
      if (isUnauthorized(error)) {
        recoverFromExpiredLogin();
      }
    }
  }
}
