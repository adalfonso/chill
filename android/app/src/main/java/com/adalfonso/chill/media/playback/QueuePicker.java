package com.adalfonso.chill.media.playback;

import com.adalfonso.chill.media.library.LibraryClient;
import com.adalfonso.chill.media.library.LibraryTree;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.json.JSONException;

/**
 * Decides which queue the native player gets: the one a chosen entry belongs to, or the saved one
 * when Android asks to resume. It knows nothing of the player itself, so it can be tested without
 * a phone. {@link NativePlayback#playable} turns its answer into something to play.
 */
public final class QueuePicker {

  /** How many tracks "Shuffle all" queues. */
  static final int SHUFFLE_COUNT = 50;

  private final LibraryClient library;
  private final BooleanSupplier hasLogin;
  private final QueueStore store;
  private final Runnable takeSession;

  /**
   * Builds a picker from what it needs to find a queue and hand over the session.
   *
   * @param library where the tracks are fetched
   * @param hasLogin whether anybody is signed in
   * @param store where the last queue is saved
   * @param takeSession gives the media session to the native player
   */
  public QueuePicker(
      LibraryClient library, BooleanSupplier hasLogin, QueueStore store, Runnable takeSession) {
    this.library = library;
    this.hasLogin = hasLogin;
    this.store = store;
    this.takeSession = takeSession;
  }

  /**
   * What to play for a chosen entry: the whole album or playlist it is in, starting at the chosen
   * track, or random tracks. Tracks that cannot be read are left out. Blocks, so call it off the
   * main thread; for that reason the caller hands over the session itself afterwards.
   *
   * @param mediaId the chosen entry
   * @return the queue and where to start in it
   * @throws IOException when the server cannot answer or there is nothing to play
   */
  public QueueSnapshot chosen(String mediaId) throws IOException {
    LibraryTree.Target target = LibraryTree.parse(mediaId);
    List<String> tracks =
        tracksOf(target).stream().filter(track -> idOf(track).isPresent()).toList();

    if (tracks.isEmpty()) {
      throw new IOException("nothing to play");
    }

    List<String> ids = tracks.stream().map(track -> idOf(track).orElseThrow()).toList();

    return new QueueSnapshot(
        tracks, LibraryTree.startIndex(ids, target.trackId()), 0, false, List.of());
  }

  /**
   * The saved queue, for when Android asks what to play with nothing loaded. The native player
   * takes the session first, but only when the queue is to be played, since Android also asks just
   * to describe what was last playing. With no login the saved queue is deleted. Call it on the
   * main thread, where the session is handed over.
   *
   * @param isForPlayback false when only a description is wanted
   * @return the saved queue, or empty when there is none or nobody is signed in
   */
  public Optional<QueueSnapshot> resumed(boolean isForPlayback) {
    if (!hasLogin.getAsBoolean()) {
      store.delete();

      return Optional.empty();
    }

    Optional<QueueSnapshot> saved = store.load();

    if (isForPlayback && saved.isPresent()) {
      takeSession.run();
    }

    return saved;
  }

  /**
   * Fetches the tracks of the list an entry belongs to.
   *
   * @param target the chosen entry
   * @return its tracks as the server sent them; none when the entry is not something to play
   * @throws IOException when the server cannot answer
   */
  private List<String> tracksOf(LibraryTree.Target target) throws IOException {
    return switch (target.kind()) {
      case SHUFFLE -> library.randomTracks(SHUFFLE_COUNT);
      case ALBUM, TRACK_IN_ALBUM -> library.albumTracks(target.listId());
      case PLAYLIST, TRACK_IN_PLAYLIST -> library.playlistTracks(target.listId());
      default -> List.of();
    };
  }

  /**
   * Reads a track's id.
   *
   * @param json the track as sent
   * @return its id as text, or empty when the track cannot be read
   */
  private static Optional<String> idOf(String json) {
    try {
      return Optional.of(String.valueOf(TrackJson.parse(json).id()));
    } catch (JSONException e) {
      return Optional.empty();
    }
  }
}
