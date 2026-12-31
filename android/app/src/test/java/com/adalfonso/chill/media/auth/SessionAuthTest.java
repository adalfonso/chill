package com.adalfonso.chill.media.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;

public class SessionAuthTest {

  private static final ServerConfig SERVER = new ServerConfig("https://chill.test/");
  private static final String REFRESH_URL = "https://chill.test/auth/refresh";

  private final FakeJar jar = new FakeJar();
  private final List<Map<String, String>> sentHeaders = new ArrayList<>();
  private Transport transport;
  private long now;

  @Before
  public void setUp() {
    jar.byUrl.put(REFRESH_URL, "__Secure-refresh_token=r1");
    jar.byUrl.put("https://chill.test", "__Secure-access_token=a1");
    transport = (method, url, headers) -> {
      sentHeaders.add(headers);

      return Reply.of(200, "", List.of("__Secure-access_token=a2; Path=/; Secure; HttpOnly"));
    };
  }

  private SessionAuth auth() {
    return new SessionAuth(
        jar, (m, u, h) -> transport.send(m, u, h), SERVER, () -> now, millis -> now += millis);
  }

  @Test
  public void a_refresh_sends_the_marker_header_and_the_refresh_cookie() {
    auth().refresh();

    assertEquals("fetch", sentHeaders.get(0).get("X-Requested-With"));
    assertEquals("__Secure-refresh_token=r1", sentHeaders.get(0).get("Cookie"));
  }

  @Test
  public void a_successful_refresh_stores_every_set_cookie_whole() {
    transport = (m, u, h) -> Reply.of(200, "", List.of("a=1; Path=/; Secure", "r=2; Path=/auth/refresh; Secure; HttpOnly; SameSite=Strict"));

    SessionAuth.Outcome outcome = auth().refresh();

    assertEquals(SessionAuth.Outcome.REFRESHED, outcome);
    assertEquals(List.of("a=1; Path=/; Secure", "r=2; Path=/auth/refresh; Secure; HttpOnly; SameSite=Strict"), jar.stored);
  }

  @Test
  public void no_refresh_cookie_is_signed_out_without_a_request() {
    jar.byUrl.remove(REFRESH_URL);

    assertEquals(SessionAuth.Outcome.SIGNED_OUT, auth().refresh());
    assertTrue(sentHeaders.isEmpty());
  }

  @Test
  public void a_401_with_an_unchanged_cookie_is_signed_out_and_does_not_loop() {
    transport = (m, u, h) -> {
      sentHeaders.add(h);

      return Reply.of(401, "", List.of());
    };
    int[] heard = {0};
    SessionAuth auth = auth();
    auth.addSignedOutListener(() -> heard[0]++);

    assertEquals(SessionAuth.Outcome.SIGNED_OUT, auth.refresh());
    assertEquals(1, sentHeaders.size());
    assertEquals(1, heard[0]);
  }

  @Test
  public void a_401_after_the_page_rotated_the_cookie_is_retried_once() {
    AtomicInteger calls = new AtomicInteger();
    transport = (m, u, h) -> {
      sentHeaders.add(h);

      if (calls.getAndIncrement() == 0) {
        jar.byUrl.put(REFRESH_URL, "__Secure-refresh_token=r2");

        return Reply.of(401, "", List.of());
      }

      return Reply.of(200, "", List.of("a=1; Path=/"));
    };

    assertEquals(SessionAuth.Outcome.REFRESHED, auth().refresh());
    assertEquals("__Secure-refresh_token=r2", sentHeaders.get(1).get("Cookie"));
  }

  @Test
  public void network_failure_and_server_errors_are_transient_and_notify_nobody() {
    int[] heard = {0};
    SessionAuth auth = auth();
    auth.addSignedOutListener(() -> heard[0]++);

    transport = (m, u, h) -> {
      throw new IOException("down");
    };
    assertEquals(SessionAuth.Outcome.TRANSIENT_FAILURE, auth.refresh());

    transport = (m, u, h) -> Reply.of(503, "", List.of());
    assertEquals(SessionAuth.Outcome.TRANSIENT_FAILURE, auth.refresh());
    assertEquals(0, heard[0]);
  }

  @Test
  public void a_lost_reply_is_asked_for_again_until_it_arrives() {
    AtomicInteger calls = new AtomicInteger();
    transport = (m, u, h) -> {
      // The first reply is lost, then there is no network at all for a moment
      switch (calls.incrementAndGet()) {
        case 1 -> throw new SocketTimeoutException("read timed out");
        case 2, 3 -> throw new UnknownHostException("chill.test");
        default -> {
          sentHeaders.add(h);

          return Reply.of(200, "", List.of("r=2; Path=/auth/refresh"));
        }
      }
    };

    assertEquals(SessionAuth.Outcome.REFRESHED, auth().refresh());
    assertEquals(4, calls.get());
    assertEquals("__Secure-refresh_token=r1", sentHeaders.get(0).get("Cookie"));
    assertEquals(List.of("r=2; Path=/auth/refresh"), jar.stored);
  }

  @Test
  public void no_try_starts_too_late_for_the_server_to_accept_the_old_token() {
    List<Long> starts = new ArrayList<>();
    transport = (m, u, h) -> {
      starts.add(now);
      now += 3_000;
      throw new SocketTimeoutException("read timed out");
    };

    assertEquals(SessionAuth.Outcome.TRANSIENT_FAILURE, auth().refresh());
    assertEquals(List.of(0L, 5_000L, 10_000L, 15_000L, 20_000L), starts);
  }

  @Test
  public void without_a_network_it_gives_up_at_once() {
    AtomicInteger calls = new AtomicInteger();
    transport = (m, u, h) -> {
      calls.incrementAndGet();
      throw new UnknownHostException("chill.test");
    };

    assertEquals(SessionAuth.Outcome.TRANSIENT_FAILURE, auth().refresh());
    assertEquals(1, calls.get());
  }

  @Test
  public void simultaneous_refreshes_make_one_request() throws Exception {
    CountDownLatch inside = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger calls = new AtomicInteger();
    transport = (m, u, h) -> {
      calls.incrementAndGet();
      inside.countDown();

      try {
        release.await();
      } catch (InterruptedException e) {
        throw new IOException(e);
      }

      return Reply.of(200, "", List.of("a=1; Path=/"));
    };
    SessionAuth auth = auth();
    SessionAuth.Outcome[] results = new SessionAuth.Outcome[2];
    Thread first = new Thread(() -> results[0] = auth.refresh());
    Thread second = new Thread(() -> results[1] = auth.refresh());

    first.start();
    inside.await();
    second.start();
    // Let the second caller reach the wait before the first request completes
    Thread.sleep(100);
    release.countDown();
    first.join();
    second.join();

    assertEquals(1, calls.get());
    assertEquals(SessionAuth.Outcome.REFRESHED, results[0]);
    assertEquals(SessionAuth.Outcome.REFRESHED, results[1]);
  }

  @Test
  public void only_the_refresh_cookie_counts_as_a_login() {
    assertTrue(auth().hasLogin());

    jar.byUrl.put(REFRESH_URL, "device_id=d1");
    assertFalse(auth().hasLogin());

    jar.byUrl.remove(REFRESH_URL);
    assertFalse(auth().hasLogin());
  }

  @Test
  public void a_refused_login_stops_counting_until_a_new_one_replaces_it() {
    jar.byUrl.put(REFRESH_URL, "__Secure-access_token=a1; __Secure-refresh_token=r1");
    transport = (m, u, h) -> Reply.of(401, "", List.of());
    SessionAuth auth = auth();
    boolean[] duringNotice = {true};
    auth.addSignedOutListener(() -> duringNotice[0] = auth.hasLogin());

    auth.refresh();
    assertFalse("already gone when the listeners hear of it", duringNotice[0]);
    assertFalse(auth.hasLogin());

    // The access cookie expiring does not make it a different login
    jar.byUrl.put(REFRESH_URL, "__Secure-refresh_token=r1");
    assertFalse(auth.hasLogin());

    jar.byUrl.put(REFRESH_URL, "__Secure-refresh_token=r2");
    assertTrue(auth.hasLogin());
  }

  @Test
  public void a_login_still_counts_when_the_server_cannot_answer() {
    transport = (m, u, h) -> Reply.of(503, "", List.of());
    SessionAuth auth = auth();

    auth.refresh();

    assertTrue(auth.hasLogin());
  }
}
