package com.adalfonso.chill.media;

import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import androidx.car.app.connection.CarConnection;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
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
  private final Runnable signOutListener = this::onLoginPageShown;
  private final CarRemoteRule carRemoteRule = new CarRemoteRule(hub);
  private final Observer<Integer> carObserver = this::onCarConnectionType;
  private final ListeningExecutorService network =
      MoreExecutors.listeningDecorator(Executors.newFixedThreadPool(2));
  private LiveData<Integer> carConnection;
  private MirrorPlayer player;
  private MediaLibrarySession session;
  private ServerConfig server;
  private SessionAuth auth;
  private QueueStore queueStore;
  private NativePlayback nativePlayback;
  private PlaybackArbiter arbiter;
  /** Whether the menu was last built for a signed-in user; null until something asks for it. */
  private volatile Boolean menuSignedIn;
  private LibraryClient library;
  private String lastQuery;
  private List<Node> lastResults = List.of();

  /** Creates the players and the media session, and starts watching the hub and the car. */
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

    ExoPlayer exo = NativePlayerFactory.create(this, auth, server);
    nativePlayback =
        new NativePlayback(exo, auth, server, queueStore, () -> arbiter.onNativeStarted());
    arbiter = new PlaybackArbiter(new Handoff());

    session =
        new MediaLibrarySession.Builder(this, player, new LibraryCallback())
            .setBitmapLoader(new AuthedBitmapLoader(http, server))
            .build();
    hub.addStateListener(hubListener);
    hub.addSignOutListener(signOutListener);
    carConnection = new CarConnection(this).getType();
    carConnection.observeForever(carObserver);
  }

  /**
   * Hands Android the session when an app such as Android Auto connects.
   *
   * @param controllerInfo who is connecting
   * @return the one media session
   */
  @Nullable
  @Override
  public MediaLibrarySession onGetSession(MediaSession.ControllerInfo controllerInfo) {
    return session;
  }

  /** Stops watching the hub and the car, and releases the session and player. */
  @Override
  public void onDestroy() {
    hub.removeStateListener(hubListener);
    hub.removeSignOutListener(signOutListener);
    carConnection.removeObserver(carObserver);
    network.shutdown();
    session.release();
    nativePlayback.release();
    player.detach();
    player.release();
    super.onDestroy();
  }

  /**
   * The web page reported its state: ends a remote connection if in a car, and lets the arbiter
   * know when the page starts playing on the phone itself. The page also reports in after a sign-in
   * or sign-out, so the car's menu is checked too.
   */
  private void onHubChanged() {
    carRemoteRule.onPageState();
    arbiter.onWebViewState(hub.state().playingHere());
    refreshMenuIfLoginChanged();
  }

  /**
   * Tells connected apps to reload the top of the browse tree when the user has signed in or out
   * since it was last built, so the car swaps between the sign-in message and the menu by itself.
   */
  private void refreshMenuIfLoginChanged() {
    Boolean shown = menuSignedIn;
    boolean hasLogin = auth.hasLogin();

    if (shown == null || shown == hasLogin) {
      return;
    }

    menuSignedIn = hasLogin;
    // MAX_VALUE is media3's "unknown count"; the apps ask for the list again either way
    session.notifyChildrenChanged(LibraryTree.ROOT, Integer.MAX_VALUE, null);
  }

  /**
   * The phone connected to a car or left it. Called with the current answer on start, too.
   *
   * @param type one of {@link CarConnection}'s connection types
   */
  private void onCarConnectionType(Integer type) {
    carRemoteRule.onCarConnection(type != CarConnection.CONNECTION_TYPE_NOT_CONNECTED);
  }

  /**
   * The web page landed on the login page. That is not proof of a sign-out: the server also sends
   * the page there when only the short-lived access cookie has expired. So playback is paused and
   * the login is refreshed to find out. If it really is gone, the refresh reports it to
   * {@link #onSignedOut}, which forgets the queue. If it is still good, or the server cannot be
   * reached, the queue is kept.
   */
  private void onLoginPageShown() {
    nativePlayback.player().pause();
    network.execute(auth::refresh);
  }

  /**
   * The login is gone: stop the native player, forget the saved queue and check the car's menu. A
   * failed refresh reports this from a background thread, so the work is handed to the main thread,
   * where the player lives.
   */
  private void onSignedOut() {
    new Handler(Looper.getMainLooper())
        .post(
            () -> {
              nativePlayback.forget();
              refreshMenuIfLoginChanged();
            });
  }

  /**
   * The top of the browse tree.
   *
   * @return the root folder
   */
  private MediaItem rootItem() {
    return browsableItem(LibraryTree.ROOT, getString(R.string.app_name));
  }

  /**
   * A folder in the browse tree.
   *
   * @param id its media id
   * @param title what the car shows
   * @return a browsable, unplayable item
   */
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

  /**
   * The one entry shown when nobody is signed in.
   *
   * @return an item that can be neither opened nor played
   */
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

  /**
   * Turns a browse entry into the item the car shows, with its cover when it has one.
   *
   * @param node the browse entry
   * @return the media item for it
   */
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
   * for a login itself, and remembers the answer for {@link #refreshMenuIfLoginChanged}.
   *
   * @param parentId the place in the tree
   * @param page which page, counting from 0
   * @param pageSize how many were asked for. Lists the server pages are capped at
   *     {@link #MAX_PAGE}; an album's or playlist's tracks are not, so an app that asks for
   *     everything gets them all
   * @return that place's entries, empty when it has none
   * @throws IOException when the server cannot answer
   * @throws SignedOutException when nobody is signed in
   */
  private List<Node> children(String parentId, int page, int pageSize) throws IOException {
    int size = Math.min(Math.max(pageSize, 1), MAX_PAGE);
    LibraryTree.Target target = LibraryTree.parse(parentId);

    return switch (target.kind()) {
      case ROOT -> {
        boolean hasLogin = auth.hasLogin();
        menuSignedIn = hasLogin;

        if (!hasLogin) {
          throw new SignedOutException();
        }

        List<String> labels =
            List.of(
                getString(R.string.car_shuffle_all),
                getString(R.string.car_playlists),
                getString(R.string.car_albums),
                getString(R.string.car_artists));

        yield LibraryTree.page(LibraryTree.rootChildren(labels), page, pageSize);
      }
      case PLAYLIST_LIST -> library.playlists(page, size);
      case ALBUM_LIST -> library.albums(page, size);
      case ARTIST_LIST -> library.artists(page, size);
      case ARTIST -> library.artistAlbums(target.listId(), page, size);
      case ALBUM ->
          LibraryTree.page(
              LibraryTree.trackNodes(parentId, library.albumTracks(target.listId())),
              page,
              pageSize);
      case PLAYLIST ->
          LibraryTree.page(
              LibraryTree.trackNodes(parentId, library.playlistTracks(target.listId())),
              page,
              pageSize);
      default -> List.of();
    };
  }

  /**
   * Search results, remembering the last query so the car's "how many" and "show me" requests for
   * it cost one server call.
   *
   * @param query what was searched for
   * @return the matches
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
   * @param mediaId the chosen entry
   * @return the queue and where to start in it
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

    /**
     * Points the media session at one side's player.
     *
     * @param side which side now has the session
     */
    @Override
    public void use(PlaybackArbiter.Side side) {
      session.setPlayer(side == PlaybackArbiter.Side.NATIVE ? nativePlayback.player() : player);
    }

    /**
     * Asks the web page to pause, unless it is remote-controlling another device: it would pass the
     * pause on and stop the music there.
     */
    @Override
    public void pauseWebView() {
      if (!hub.state().remote) {
        hub.sendCommand(MirrorCommand.of(MirrorCommand.Action.PAUSE));
      }
    }

    /**
     * Pauses the native player.
     */
    @Override
    public void pauseNative() {
      nativePlayback.player().pause();
    }
  }

  /** Answers Android Auto's requests to connect and to browse. */
  private final class LibraryCallback implements MediaLibrarySession.Callback {

    /**
     * Lets an app connect only if the {@link CallerAllowlist} allows it.
     *
     * @param mediaSession the session asked
     * @param controller the app connecting
     * @return acceptance, or rejection when it is not allowed
     */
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
     * killed. The answer is the last saved queue; the native player takes the session first, but
     * only when it is to be played, since Android also asks just to describe what was last playing.
     * With no login, which covers a sign-out while this service was not running, the queue is
     * forgotten.
     *
     * @param mediaSession the session asked
     * @param controller the app asking
     * @param isForPlayback false when only a description is wanted
     * @return the saved queue, or a failure when there is none or nobody is signed in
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

    /**
     * Returns the top of the browse tree.
     *
     * @param mediaSession the session asked
     * @param browser the app browsing
     * @param params the browser's hints, unused
     * @return the root folder, marked as searchable
     */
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
     * Returns one page of a list. A signed-out user sees only the sign-in message; a failed request
     * is an error result, never a crash.
     *
     * @param mediaSession the session asked
     * @param browser the app browsing
     * @param parentId the folder opened
     * @param page which page, counting from 0
     * @param pageSize how many were asked for
     * @param params the browser's hints, passed back
     * @return the entries, the sign-in message or an error result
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

    /**
     * The car searched: look it up, then say how many results there are.
     *
     * @param mediaSession the session asked
     * @param browser the app browsing
     * @param query what was searched for
     * @param params the browser's hints, passed back
     * @return an immediate acknowledgement; the count is sent later
     */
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

    /**
     * Returns one page of the results for a search.
     *
     * @param mediaSession the session asked
     * @param browser the app browsing
     * @param query what was searched for
     * @param page which page, counting from 0
     * @param pageSize how many were asked for
     * @param params the browser's hints, passed back
     * @return that page of matches, the sign-in message or an error result
     */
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
              int size = Math.min(pageSize, MAX_PAGE);

              return LibraryResult.ofItemList(
                  LibraryTree.page(searchResults(query), page, size).stream()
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

    /**
     * Returns one entry by id; only the top is described, since the car browses from there.
     *
     * @param mediaSession the session asked
     * @param browser the app browsing
     * @param mediaId the id asked about
     * @return the root, or a bare item with that id
     */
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
     * The car chose something to play. It is turned into its queue (the album or playlist it is in,
     * or random tracks), the native player takes the session, and playback starts at the chosen
     * track. Anything that is not from our tree is refused, because media3's default asks {@link
     * #onAddMediaItems}. When the queue cannot be fetched, the car is told why.
     *
     * @param mediaSession the session asked
     * @param controller the app choosing
     * @param mediaItems what was chosen
     * @param startIndex where the caller wants to start
     * @param startPositionMs the position to start at
     * @return the queue to play; fails when it cannot be fetched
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
     * Refuses items from other apps. media3's default accepts any item that carries a web address,
     * but this app only plays queues it built itself.
     *
     * @param mediaSession the session asked
     * @param controller the app asking
     * @param mediaItems what it wants to add
     * @return always a failure
     */
    @Override
    public ListenableFuture<List<MediaItem>> onAddMediaItems(
        MediaSession mediaSession,
        MediaSession.ControllerInfo controller,
        List<MediaItem> mediaItems) {
      return Futures.immediateFailedFuture(
          new UnsupportedOperationException("only Chill's own queues can be played"));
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
