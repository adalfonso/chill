package com.adalfonso.chill.media;

import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.LibraryResult;
import androidx.media3.session.MediaLibraryService;
import androidx.media3.session.MediaSession;
import androidx.media3.session.SessionError;
import com.adalfonso.chill.R;
import com.adalfonso.chill.media.auth.AuthedHttp;
import com.adalfonso.chill.media.auth.HttpTransport;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import com.adalfonso.chill.media.auth.SignedOutException;
import com.adalfonso.chill.media.auth.WebViewCookieJar;
import com.adalfonso.chill.media.library.AuthedBitmapLoader;
import com.adalfonso.chill.media.library.LibraryClient;
import com.adalfonso.chill.media.library.LibraryTree;
import com.adalfonso.chill.media.library.Node;
import com.adalfonso.chill.media.playback.NativePlayback;
import com.adalfonso.chill.media.playback.NativePlayerFactory;
import com.adalfonso.chill.media.playback.PlaybackArbiter;
import com.adalfonso.chill.media.playback.QueueStore;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.google.common.util.concurrent.MoreExecutors;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executors;

/**
 * The media service Android Auto connects to (an Android "Service" is a background
 * component with no screen that other apps can connect to). It hosts the media session
 * and the car's browse tree of the library: Shuffle all, Playlists, Albums and Artists.
 * Choosing something plays it on the native player; until the phone's own player is moved
 * over, a page that starts playing takes the session back. Only apps on the
 * {@link CallerAllowlist} may connect.
 */
@UnstableApi
public final class ChillMediaService extends MediaLibraryService {

  /** Most entries returned for one page of a list; Android Auto shows only a limited number. */
  private static final int MAX_PAGE = 100;

  /** Most results asked for per kind (artists, albums, tracks) in a search. */
  private static final int SEARCH_LIMIT = 20;

  /** How many tracks "Shuffle all" queues. */
  private static final int SHUFFLE_COUNT = 50;

  private final MediaBridgeHub hub = MediaBridgeHub.instance();
  private final MediaBridgeHub.StateListener hubListener = this::onHubChanged;
  private final Runnable signOutListener = this::onSignedOut;
  private final ListeningExecutorService network =
      MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2));
  private MirrorPlayer player;
  private MediaLibrarySession session;
  private ServerConfig server;
  private SessionAuth auth;
  private QueueStore queueStore;
  private NativePlayback nativePlayback;
  private PlaybackArbiter arbiter;
  private LibraryClient library;
  private String lastQuery;
  private List<Node> lastResults = List.of();

  /** Creates the players and the media session, and starts watching the hub. */
  @Override
  public void onCreate() {
    super.onCreate();
    player = new MirrorPlayer(Looper.getMainLooper(), hub);

    server = ServerConfig.fromCapacitor(this);
    HttpTransport transport = new HttpTransport();
    auth = new SessionAuth(new WebViewCookieJar(), transport, server);
    AuthedHttp http = new AuthedHttp(auth, transport, server);
    library = new LibraryClient(http);
    // The no-backup folder keeps the queue out of Android's cloud backups
    queueStore = new QueueStore(new File(getNoBackupFilesDir(), "queue.json").toPath());
    auth.addSignedOutListener(this::onSignedOut);

    ExoPlayer exo = NativePlayerFactory.create(this, auth);
    nativePlayback =
        new NativePlayback(exo, auth, server, queueStore, () -> arbiter.onNativeStarted());
    arbiter = new PlaybackArbiter(new Handoff());

    session =
        new MediaLibrarySession.Builder(this, player, new LibraryCallback())
            .setBitmapLoader(new AuthedBitmapLoader(http, server))
            .build();
    hub.addStateListener(hubListener);
    hub.addSignOutListener(signOutListener);
  }

  /** Hands Android the session when an app such as Android Auto connects. */
  @Nullable
  @Override
  public MediaLibrarySession onGetSession(MediaSession.ControllerInfo controllerInfo) {
    return session;
  }

  /** Stops watching the hub and releases the session and player. */
  @Override
  public void onDestroy() {
    hub.removeStateListener(hubListener);
    hub.removeSignOutListener(signOutListener);
    network.shutdown();
    session.release();
    nativePlayback.release();
    player.detach();
    player.release();
    super.onDestroy();
  }

  /** Lets the arbiter know when the web page starts playing. */
  private void onHubChanged() {
    arbiter.onWebViewState(hub.state().isPlaying);
  }

  /**
   * The login is gone: stop the native player and forget the saved queue. The web page signing out
   * and a failed refresh both report this, the latter from a background thread, so the work is
   * handed to the main thread, where the player lives.
   */
  private void onSignedOut() {
    new Handler(Looper.getMainLooper()).post(() -> nativePlayback.forget());
  }

  /** The top of the browse tree. */
  private MediaItem rootItem() {
    return browsableItem(LibraryTree.ROOT, getString(R.string.app_name));
  }

  private static MediaItem browsableItem(String id, String title) {
    return new MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            new MediaMetadata.Builder()
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setTitle(title)
                .build())
        .build();
  }

  /** The one entry shown when nobody is signed in. */
  private MediaItem signInItem() {
    return new MediaItem.Builder()
        .setMediaId("chill-sign-in")
        .setMediaMetadata(
            new MediaMetadata.Builder()
                .setIsBrowsable(false)
                .setIsPlayable(false)
                .setTitle(getString(R.string.car_sign_in_on_phone))
                .build())
        .build();
  }

  /** Turns a browse entry into the item the car shows, with its cover when it has one. */
  private MediaItem toItem(Node node) {
    MediaMetadata.Builder metadata =
        new MediaMetadata.Builder()
            .setIsBrowsable(node.browsable())
            .setIsPlayable(node.playable())
            .setTitle(node.title())
            .setArtist(node.subtitle().isEmpty() ? null : node.subtitle());

    if (node.artFilename() != null) {
      metadata.setArtworkUri(
          Uri.parse(
              server.url("/api/v1/media/cover/" + Uri.encode(node.artFilename()) + "?size=256")));
    }

    return new MediaItem.Builder().setMediaId(node.id()).setMediaMetadata(metadata.build()).build();
  }

  /**
   * The entries under a place in the tree. The top is built without asking the server, so it checks
   * for a login itself.
   *
   * @throws IOException when the server cannot answer
   * @throws SignedOutException when nobody is signed in
   */
  private List<Node> children(String parentId, int page, int pageSize) throws IOException {
    int size = Math.min(Math.max(pageSize, 1), MAX_PAGE);
    LibraryTree.Target target = LibraryTree.parse(parentId);

    return switch (target.kind()) {
      case ROOT -> {
        if (!auth.hasLogin()) {
          throw new SignedOutException();
        }

        yield LibraryTree.rootChildren(
            List.of(
                getString(R.string.car_shuffle_all),
                getString(R.string.car_playlists),
                getString(R.string.car_albums),
                getString(R.string.car_artists)));
      }
      case PLAYLIST_LIST -> library.playlists(page, size);
      case ALBUM_LIST -> library.albums(page, size);
      case ARTIST_LIST -> library.artists(page, size);
      case ARTIST -> library.artistAlbums(target.listId(), page, size);
      case ALBUM -> LibraryTree.trackNodes(parentId, library.albumTracks(target.listId()));
      case PLAYLIST -> LibraryTree.trackNodes(parentId, library.playlistTracks(target.listId()));
      default -> List.of();
    };
  }

  /**
   * Search results, remembering the last query so the car's "how many" and "show me" requests
   * for it cost one server call.
   *
   * @throws IOException when the server cannot answer
   */
  private synchronized List<Node> searchResults(String query) throws IOException {
    if (!query.equals(lastQuery)) {
      lastResults = library.search(query, SEARCH_LIMIT);
      lastQuery = query;
    }

    return lastResults;
  }

  /**
   * What to play for a chosen entry: the queue it belongs to and where in it to start.
   *
   * @throws IOException when the server cannot answer
   */
  private MediaSession.MediaItemsWithStartPosition queueFor(String mediaId) throws IOException {
    LibraryTree.Target target = LibraryTree.parse(mediaId);
    List<String> tracks =
        switch (target.kind()) {
          case SHUFFLE -> library.randomTracks(SHUFFLE_COUNT);
          case ALBUM, TRACK_IN_ALBUM -> library.albumTracks(target.listId());
          case PLAYLIST, TRACK_IN_PLAYLIST -> library.playlistTracks(target.listId());
          default -> List.of();
        };
    List<MediaItem> items = nativePlayback.items(tracks);
    int start =
        LibraryTree.startIndex(items.stream().map(item -> item.mediaId).toList(), target.trackId());

    if (items.isEmpty()) {
      throw new IOException("nothing to play");
    }

    return new MediaSession.MediaItemsWithStartPosition(items, start, 0);
  }

  /** Points the media session at the mirror or the native player, and pauses whichever loses. */
  private final class Handoff implements PlaybackArbiter.Handoff {

    @Override
    public void use(PlaybackArbiter.Side side) {
      session.setPlayer(side == PlaybackArbiter.Side.NATIVE ? nativePlayback.player() : player);
    }

    @Override
    public void pauseWebView() {
      hub.sendCommand(MirrorCommand.of(MirrorCommand.Action.PAUSE));
    }

    @Override
    public void pauseNative() {
      nativePlayback.player().pause();
    }
  }

  /** Answers Android Auto's requests to connect and to browse. */
  private final class LibraryCallback implements MediaLibrarySession.Callback {

    /** Lets an app connect only if the {@link CallerAllowlist} allows it. */
    @Override
    public MediaSession.ConnectionResult onConnect(
        MediaSession mediaSession, MediaSession.ControllerInfo controller) {
      if (!CallerAllowlist.isAllowed(controller.getPackageName(), getPackageName())) {
        return MediaSession.ConnectionResult.reject();
      }

      return MediaLibrarySession.Callback.super.onConnect(mediaSession, controller);
    }

    /**
     * Android asks what to play when the car taps Chill with nothing loaded, even if the app was
     * killed. The answer is the last saved queue; the native player takes the session first, but only
     * when it is to be played, since Android also asks just to describe what was last playing. With
     * no login, which covers a sign-out while this service was not running, the queue is forgotten.
     */
    @Override
    public ListenableFuture<MediaSession.MediaItemsWithStartPosition> onPlaybackResumption(
        MediaSession mediaSession, MediaSession.ControllerInfo controller, boolean isForPlayback) {
      if (!auth.hasLogin()) {
        queueStore.delete();

        return Futures.immediateFailedFuture(new UnsupportedOperationException("signed out"));
      }

      return nativePlayback
          .savedQueue()
          .map(
              queue -> {
                if (isForPlayback) {
                  arbiter.onNativeStarted();
                }

                return Futures.immediateFuture(queue);
              })
          .orElseGet(
              () ->
                  Futures.<MediaSession.MediaItemsWithStartPosition>immediateFailedFuture(
                      new UnsupportedOperationException("no saved queue")));
    }

    /** Returns the top of the browse tree. */
    @Override
    public ListenableFuture<LibraryResult<MediaItem>> onGetLibraryRoot(
        MediaLibrarySession mediaSession,
        MediaSession.ControllerInfo browser,
        @Nullable LibraryParams params) {
      // Tells Android Auto this app can be searched
      Bundle extras = new Bundle();
      extras.putBoolean("android.media.browse.SEARCH_SUPPORTED", true);

      return Futures.immediateFuture(
          LibraryResult.ofItem(rootItem(), new LibraryParams.Builder().setExtras(extras).build()));
    }

    /**
     * Returns one page of a list. A signed-out user sees only the sign-in message; a failed
     * request is an error result, never a crash.
     */
    @Override
    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> onGetChildren(
        MediaLibrarySession mediaSession,
        MediaSession.ControllerInfo browser,
        String parentId,
        int page,
        int pageSize,
        @Nullable LibraryParams params) {
      return network.submit(
          () -> {
            try {
              ImmutableList<MediaItem> items =
                  children(parentId, page, pageSize).stream()
                      .map(ChillMediaService.this::toItem)
                      .collect(ImmutableList.toImmutableList());

              return LibraryResult.ofItemList(items, params);
            } catch (SignedOutException e) {
              return LibraryResult.ofItemList(ImmutableList.of(signInItem()), params);
            } catch (IOException e) {
              return LibraryResult.<ImmutableList<MediaItem>>ofError(
                  LibraryResult.RESULT_ERROR_IO);
            }
          });
    }

    /** The car searched: look it up, then say how many results there are. */
    @Override
    public ListenableFuture<LibraryResult<Void>> onSearch(
        MediaLibrarySession mediaSession,
        MediaSession.ControllerInfo browser,
        String query,
        @Nullable LibraryParams params) {
      network.execute(
          () -> {
            try {
              mediaSession.notifySearchResultChanged(
                  browser, query, searchResults(query).size(), params);
            } catch (IOException e) {
              mediaSession.notifySearchResultChanged(browser, query, 0, params);
            }
          });

      return Futures.immediateFuture(LibraryResult.ofVoid());
    }

    /** Returns one page of the results for a search. */
    @Override
    public ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> onGetSearchResult(
        MediaLibrarySession mediaSession,
        MediaSession.ControllerInfo browser,
        String query,
        int page,
        int pageSize,
        @Nullable LibraryParams params) {
      return network.submit(
          () -> {
            try {
              List<Node> results = searchResults(query);
              int size = Math.min(Math.max(pageSize, 1), MAX_PAGE);
              int from = Math.min(page * size, results.size());

              return LibraryResult.ofItemList(
                  results.subList(from, Math.min(from + size, results.size())).stream()
                      .map(ChillMediaService.this::toItem)
                      .collect(ImmutableList.toImmutableList()),
                  params);
            } catch (SignedOutException e) {
              return LibraryResult.ofItemList(ImmutableList.of(signInItem()), params);
            } catch (IOException e) {
              return LibraryResult.<ImmutableList<MediaItem>>ofError(
                  LibraryResult.RESULT_ERROR_IO);
            }
          });
    }

    /** Returns one entry by id; only the top is described, since the car browses from there. */
    @Override
    public ListenableFuture<LibraryResult<MediaItem>> onGetItem(
        MediaLibrarySession mediaSession, MediaSession.ControllerInfo browser, String mediaId) {
      MediaItem item =
          LibraryTree.ROOT.equals(mediaId)
              ? rootItem()
              : new MediaItem.Builder().setMediaId(mediaId).build();

      return Futures.immediateFuture(LibraryResult.ofItem(item, null));
    }

    /**
     * The car chose something to play. It is turned into its queue (the album or playlist it is
     * in, or random tracks), the native player takes the session, and playback starts at the
     * chosen track. Anything that is not from our tree is left to media3's default. When the queue
     * cannot be fetched, the car is told why.
     */
    @Override
    public ListenableFuture<MediaSession.MediaItemsWithStartPosition> onSetMediaItems(
        MediaSession mediaSession,
        MediaSession.ControllerInfo controller,
        List<MediaItem> mediaItems,
        int startIndex,
        long startPositionMs) {
      boolean ours =
          mediaItems.size() == 1
              && LibraryTree.parse(mediaItems.get(0).mediaId).kind()
                  != LibraryTree.Kind.UNKNOWN;

      if (!ours) {
        return MediaLibrarySession.Callback.super.onSetMediaItems(
            mediaSession, controller, mediaItems, startIndex, startPositionMs);
      }

      ListenableFuture<MediaSession.MediaItemsWithStartPosition> fetched =
          network.submit(() -> queueFor(mediaItems.get(0).mediaId));
      reportFailure(fetched);

      // The queue is fetched off the main thread; the player swap must happen on it
      return Futures.transform(
          fetched,
          queue -> {
            arbiter.onNativeStarted();

            return queue;
          },
          ContextCompat.getMainExecutor(ChillMediaService.this));
    }

    /**
     * Shows an error in the car if fetching a chosen queue fails, since media3 says nothing itself.
     *
     * @param fetched the queue being fetched
     */
    private void reportFailure(ListenableFuture<?> fetched) {
      Futures.addCallback(
          fetched,
          new FutureCallback<Object>() {
            @Override
            public void onSuccess(Object queue) {}

            @Override
            public void onFailure(Throwable cause) {
              session.sendError(
                  cause instanceof SignedOutException
                      ? new SessionError(
                          SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED,
                          getString(R.string.car_sign_in_on_phone))
                      : new SessionError(
                          SessionError.ERROR_IO, getString(R.string.car_play_failed)));
            }
          },
          ContextCompat.getMainExecutor(ChillMediaService.this));
    }
  }
}
