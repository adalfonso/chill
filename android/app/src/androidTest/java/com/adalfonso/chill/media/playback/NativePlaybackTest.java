package com.adalfonso.chill.media.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.ByteArrayDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.MediaSession;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.adalfonso.chill.media.auth.CookieJar;
import com.adalfonso.chill.media.auth.Reply;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Runs {@link NativePlayback} over a real ExoPlayer and a real queue file. The server is faked:
 * streams are refused with a 401 unless a test supplies audio, and the login refresh answers whatever the test sets.
 */
@UnstableApi
@RunWith(AndroidJUnit4.class)
public class NativePlaybackTest {

  private static final ServerConfig SERVER = new ServerConfig("https://chill.test");
  private static final long TIMEOUT_MS = 30_000;

  private final Context context = ApplicationProvider.getApplicationContext();
  private final File file = new File(context.getCacheDir(), "playback-test-queue.json");
  private final QueueStore store = new QueueStore(file.toPath());
  private final AtomicInteger refreshes = new AtomicInteger();
  private final AtomicInteger errors = new AtomicInteger();
  private volatile int refreshStatus = 200;
  /** Holds each refresh until it is opened; open unless a test closes it. */
  private volatile CountDownLatch refreshGate = new CountDownLatch(0);
  private NativePlayback playback;
  private DataSource.Factory source = RefusedSource::new;

  @After
  public void tearDown() {
    release();
    store.delete();
  }

  @Test
  public void the_queue_resumes_on_the_same_track_and_position() throws Exception {
    start();
    onMain(() -> playback.player().setMediaItems(playback.items(tracks(3)), 1, 30_000));
    release();
    waitUntil(file::exists);

    start();
    MediaSession.MediaItemsWithStartPosition saved = playback.playable(store.load().orElseThrow());

    assertEquals(
        List.of("0", "1", "2"),
        saved.mediaItems.stream().map(item -> item.mediaId).collect(Collectors.toList()));
    assertEquals(1, saved.startIndex);
    assertEquals(30_000, saved.startPositionMs);
  }

  @Test
  public void a_finished_queue_resumes_from_the_top() throws Exception {
    byte[] audio = silence();
    source = () -> new ByteArrayDataSource(audio);
    start();
    onMain(
        () -> {
          playback.player().setMediaItems(playback.items(tracks(2)), 1, 0);
          playback.player().prepare();
          playback.player().play();
        });
    waitUntil(this::finished);
    release();
    Thread.sleep(1_000);

    start();
    MediaSession.MediaItemsWithStartPosition saved = playback.playable(store.load().orElseThrow());

    assertEquals(0, saved.startIndex);
    assertEquals(0, saved.startPositionMs);
  }

  @Test
  public void a_save_still_pending_cannot_bring_back_a_forgotten_queue() throws Exception {
    start();

    // A long queue keeps the save busy while the sign-out arrives
    onMain(
        () -> {
          playback.player().setMediaItems(playback.items(tracks(5_000)));
          playback.forget();
        });
    Thread.sleep(3_000);

    assertFalse(file.exists());
  }

  @Test
  public void a_stream_that_stays_refused_is_retried_only_once() throws Exception {
    start();
    play();
    waitUntil(() -> errors.get() >= 2);
    Thread.sleep(1_000);

    assertEquals(1, refreshes.get());
  }

  @Test
  public void a_temporary_refresh_failure_leaves_another_retry() throws Exception {
    refreshStatus = 503;
    start();
    play();
    waitUntil(() -> refreshes.get() == 1);
    Thread.sleep(1_000);

    // What pressing play does after a playback error
    onMain(() -> playback.player().prepare());

    waitUntil(() -> refreshes.get() == 2);
  }

  @Test
  public void a_refreshed_login_carries_on_at_the_same_place() throws Exception {
    start();
    onMain(
        () -> {
          playback.player().setMediaItems(playback.items(tracks(3)), 1, 30_000);
          playback.player().prepare();
        });
    waitUntil(() -> errors.get() >= 2);

    assertEquals("1 at 30000", place());
  }

  @Test
  public void a_track_chosen_while_the_login_refreshes_is_kept() throws Exception {
    refreshGate = new CountDownLatch(1);
    start();
    onMain(
        () -> {
          playback.player().setMediaItems(playback.items(tracks(3)), 0, 30_000);
          playback.player().prepare();
        });
    waitUntil(() -> refreshes.get() == 1);

    onMain(() -> playback.player().seekToNextMediaItem());
    refreshGate.countDown();
    // The chosen track is refused too, which shows the player was started again
    waitUntil(() -> errors.get() >= 2);

    assertEquals("1 at 0", place());
  }

  /** The current track's index and position, as "index at milliseconds". */
  private String place() {
    String[] place = {""};
    onMain(
        () ->
            place[0] =
                playback.player().getCurrentMediaItemIndex()
                    + " at "
                    + playback.player().getCurrentPosition());

    return place[0];
  }

  /** Blocks a refresh until {@link #refreshGate} opens. */
  private void waitAtGate() throws IOException {
    try {
      refreshGate.await();
    } catch (InterruptedException e) {
      throw new IOException(e);
    }
  }

  private boolean finished() {
    boolean[] ended = {false};
    onMain(() -> ended[0] = playback.player().getPlaybackState() == Player.STATE_ENDED);

    return ended[0];
  }

  /** A tenth of a second of silence as a WAV file: 8 kHz, one channel, 16 bits. */
  private static byte[] silence() {
    int size = 1_600;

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

  private void play() {
    onMain(
        () -> {
          playback.player().setMediaItems(playback.items(tracks(1)));
          playback.player().prepare();
        });
  }

  private void start() {
    CookieJar jar =
        new CookieJar() {
          @Override
          public String cookies(String url) {
            return "refresh_token=r";
          }

          @Override
          public void store(String url, String setCookie) {}
        };
    SessionAuth auth =
        new SessionAuth(
            jar,
            (method, url, headers) -> {
              refreshes.incrementAndGet();
              waitAtGate();

              return new Reply(refreshStatus, new byte[0], List.of("access_token=a"));
            },
            SERVER);

    onMain(
        () -> {
          ExoPlayer exo =
              new ExoPlayer.Builder(context)
                  .setMediaSourceFactory(new DefaultMediaSourceFactory(source))
                  .build();
          exo.addListener(
              new Player.Listener() {
                @Override
                public void onPlayerError(PlaybackException error) {
                  errors.incrementAndGet();
                }
              });
          playback = new NativePlayback(exo, auth, SERVER, store, () -> {});
        });
  }

  private void release() {
    if (playback != null) {
      NativePlayback releasing = playback;
      playback = null;
      onMain(releasing::release);
    }
  }

  private static List<String> tracks(int count) {
    return IntStream.range(0, count)
        .mapToObj(id -> "{\"id\":" + id + ",\"title\":\"Track " + id + "\"}")
        .collect(Collectors.toList());
  }

  private static void onMain(Runnable runnable) {
    InstrumentationRegistry.getInstrumentation().runOnMainSync(runnable);
  }

  private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.currentTimeMillis() + TIMEOUT_MS;

    while (!condition.getAsBoolean()) {
      if (System.currentTimeMillis() > deadline) {
        throw new AssertionError("Condition not met in time");
      }

      Thread.sleep(50);
    }
  }

  /** A stream the server refuses because the login expired. */
  private static final class RefusedSource implements DataSource {

    @Override
    public void addTransferListener(TransferListener listener) {}

    @Override
    public long open(DataSpec spec) throws HttpDataSource.InvalidResponseCodeException {
      throw new HttpDataSource.InvalidResponseCodeException(
          401, "Unauthorized", null, Map.of(), spec, new byte[0]);
    }

    @Override
    public int read(byte[] buffer, int offset, int length) {
      return -1;
    }

    @Nullable
    @Override
    public Uri getUri() {
      return null;
    }

    @Override
    public void close() {}
  }
}
