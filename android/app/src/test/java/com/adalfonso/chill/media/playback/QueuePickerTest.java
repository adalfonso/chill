package com.adalfonso.chill.media.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.adalfonso.chill.media.auth.AuthedHttp;
import com.adalfonso.chill.media.auth.FakeJar;
import com.adalfonso.chill.media.auth.Reply;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import com.adalfonso.chill.media.auth.Transport;
import com.adalfonso.chill.media.library.LibraryClient;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class QueuePickerTest {

  private static final String ONE = "{\"id\":1,\"title\":\"a\"}";
  private static final String TWO = "{\"id\":2,\"title\":\"b\"}";
  private static final String THREE = "{\"id\":3,\"title\":\"c\"}";
  private static final QueueSnapshot SAVED =
      new QueueSnapshot(List.of(ONE, TWO), 1, 41_000, false, List.of());

  @Rule public TemporaryFolder folder = new TemporaryFolder();

  private final List<String> urls = new ArrayList<>();
  private List<String> tracks = List.of(ONE, TWO, THREE);
  private int status = 200;
  private boolean signedIn = true;
  private int sessionsTaken;
  private QueueStore store;
  private QueuePicker picker;

  @Before
  public void setUp() {
    ServerConfig server = new ServerConfig("https://chill.test");
    FakeJar jar = new FakeJar();
    jar.byUrl.put("https://chill.test", "access=a");
    Transport transport =
        (method, url, headers) -> {
          urls.add(url);

          return Reply.of(
              status,
              tracks.stream().collect(Collectors.joining(",", "{\"result\":{\"data\":[", "]}}")),
              List.of());
        };
    AuthedHttp http = new AuthedHttp(new SessionAuth(jar, transport, server), transport, server);

    store = new QueueStore(folder.getRoot().toPath().resolve("queue.json"));
    picker =
        new QueuePicker(new LibraryClient(http), () -> signedIn, store, () -> sessionsTaken++);
  }

  private JSONObject asked(String route) throws Exception {
    assertEquals(1, urls.size());

    String url = urls.get(0);
    assertTrue(url, url.contains("/api/v1/trpc/" + route + "?input="));

    return new JSONObject(
        URLDecoder.decode(url.substring(url.indexOf("?input=") + 7), StandardCharsets.UTF_8));
  }

  private static List<Long> ids(QueueSnapshot queue) throws Exception {
    List<Long> ids = new ArrayList<>();

    for (String track : queue.tracks()) {
      ids.add(TrackJson.parse(track).id());
    }

    return ids;
  }

  @Test
  public void a_track_in_an_album_queues_the_album_from_that_track() throws Exception {
    QueueSnapshot queue = picker.chosen("album:7/track:2");

    assertEquals(7, asked("track.get").getInt("album_id"));
    assertEquals(List.of(1L, 2L, 3L), ids(queue));
    assertEquals(1, queue.index());
    assertEquals(0, queue.positionMs());
  }

  @Test
  public void a_track_in_a_playlist_queues_the_playlist_from_that_track() throws Exception {
    QueueSnapshot queue = picker.chosen("playlist:9/track:3");

    assertEquals(9, asked("playlist.tracks").getInt("id"));
    assertEquals(List.of(1L, 2L, 3L), ids(queue));
    assertEquals(2, queue.index());
  }

  @Test
  public void a_whole_album_starts_at_its_first_track() throws Exception {
    QueueSnapshot queue = picker.chosen("album:7");

    assertEquals(7, asked("track.get").getInt("album_id"));
    assertEquals(0, queue.index());
  }

  @Test
  public void a_whole_playlist_starts_at_its_first_track() throws Exception {
    QueueSnapshot queue = picker.chosen("playlist:9");

    assertEquals(9, asked("playlist.tracks").getInt("id"));
    assertEquals(0, queue.index());
  }

  @Test
  public void shuffle_asks_for_fifty_random_tracks() throws Exception {
    QueueSnapshot queue = picker.chosen("shuffle");

    assertEquals(50, asked("track.getRandomTracks").getInt("limit"));
    assertEquals(0, queue.index());
  }

  @Test
  public void an_unreadable_track_is_left_out_without_moving_the_start() throws Exception {
    tracks = List.of("{\"title\":\"no id\"}", ONE, TWO);

    QueueSnapshot queue = picker.chosen("album:7/track:2");

    assertEquals(List.of(1L, 2L), ids(queue));
    assertEquals(1, queue.index());
  }

  @Test
  public void an_empty_album_is_an_error() {
    tracks = List.of();

    assertThrows(IOException.class, () -> picker.chosen("album:7"));
  }

  @Test
  public void an_entry_that_only_opens_a_list_is_an_error_and_asks_nothing() {
    assertThrows(IOException.class, () -> picker.chosen("artist:4"));
    assertEquals(List.of(), urls);
  }

  @Test
  public void a_server_error_is_passed_on() {
    status = 500;

    assertThrows(IOException.class, () -> picker.chosen("album:7"));
  }

  @Test
  public void resuming_to_play_returns_the_saved_queue_and_takes_the_session() throws Exception {
    store.save(SAVED);

    assertEquals(SAVED, picker.resumed(true).orElseThrow());
    assertEquals(1, sessionsTaken);
  }

  @Test
  public void describing_the_last_queue_leaves_the_session_alone() throws Exception {
    store.save(SAVED);

    assertEquals(SAVED, picker.resumed(false).orElseThrow());
    assertEquals(0, sessionsTaken);
  }

  @Test
  public void with_nothing_saved_the_session_is_left_alone() {
    assertFalse(picker.resumed(true).isPresent());
    assertEquals(0, sessionsTaken);
  }

  @Test
  public void signed_out_nothing_resumes_and_the_saved_queue_is_deleted() throws Exception {
    store.save(SAVED);
    signedIn = false;

    assertFalse(picker.resumed(true).isPresent());
    assertEquals(0, sessionsTaken);
    assertFalse(store.load().isPresent());
  }
}
