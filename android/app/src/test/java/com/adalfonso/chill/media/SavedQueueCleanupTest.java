package com.adalfonso.chill.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.adalfonso.chill.media.auth.FakeJar;
import com.adalfonso.chill.media.auth.Reply;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import com.adalfonso.chill.media.auth.Transport;
import com.adalfonso.chill.media.playback.QueueSnapshot;
import com.adalfonso.chill.media.playback.QueueStore;
import java.net.ConnectException;
import java.util.List;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SavedQueueCleanupTest {

  private static final ServerConfig SERVER = new ServerConfig("https://chill.test");

  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  private final MediaBridgeHub hub = new MediaBridgeHub(() -> 0, Runnable::run);
  private final FakeJar jar = new FakeJar();
  private int requests;
  private QueueStore store;

  @Before
  public void saveAQueue() throws Exception {
    store = new QueueStore(folder.getRoot().toPath().resolve("queue.json"));
    store.save(
        new QueueSnapshot(List.of("{\"id\":1,\"title\":\"Song\"}"), 0, 0, false, List.of()));
    jar.byUrl.put(SERVER.refreshUrl(), "refresh_token=r");
  }

  @Test
  public void signing_out_deletes_the_queue_without_asking_the_server() {
    jar.byUrl.clear();

    showLoginPage((method, url, headers) -> reply(200));

    assertFalse(store.load().isPresent());
    assertEquals(0, requests);
  }

  @Test
  public void a_login_the_server_ended_deletes_the_queue() {
    showLoginPage((method, url, headers) -> reply(401));

    assertFalse(store.load().isPresent());
  }

  @Test
  public void a_login_that_is_still_good_keeps_the_queue() {
    showLoginPage((method, url, headers) -> reply(200));

    assertTrue(store.load().isPresent());
  }

  @Test
  public void an_unreachable_server_keeps_the_queue() {
    showLoginPage(
        (method, url, headers) -> {
          throw new ConnectException();
        });

    assertTrue(store.load().isPresent());
  }

  @Test
  public void a_running_service_is_left_to_do_it() {
    jar.byUrl.clear();
    Runnable service = () -> {};
    hub.addSignOutListener(service);

    showLoginPage((method, url, headers) -> reply(401));
    assertTrue(store.load().isPresent());

    hub.removeSignOutListener(service);
    showLoginPage((method, url, headers) -> reply(401));
    assertFalse(store.load().isPresent());
  }

  /** Reports the login page, with the server answering a refresh as given. */
  private void showLoginPage(Transport transport) {
    new SavedQueueCleanup(hub, new SessionAuth(jar, transport, SERVER), store, Runnable::run)
        .onLoginPage();
  }

  /** Counts the request and answers it, with a new cookie as a good refresh has. */
  private Reply reply(int status) {
    requests++;

    return new Reply(status, new byte[0], List.of("refresh_token=new"));
  }
}
