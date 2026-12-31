package com.adalfonso.chill.media.auth;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import javax.net.ssl.SSLHandshakeException;

/**
 * Keeps the native side signed in using the cookies the WebView already holds. Cookies
 * are read fresh from the jar for every refresh, so a refresh the web page did in the
 * meantime is picked up and an old token is never replayed. The only one remembered is a
 * token the server refused, to know that it is no longer a login. Only one refresh runs at a
 * time; callers that arrive during it share its result.
 */
public final class SessionAuth {

  /** How a refresh ended. Only {@link #SIGNED_OUT} means the login is gone for good. */
  public enum Outcome {
    REFRESHED,
    SIGNED_OUT,
    TRANSIENT_FAILURE
  }

  /** Waits between tries. Split out so tests need not really wait. */
  interface Pause {
    /**
     * Waits.
     *
     * @param millis how long
     * @throws InterruptedException when told to stop waiting
     */
    void sleep(long millis) throws InterruptedException;
  }

  /**
   * How long after the first try another may start. The server takes a used token again for 30
   * seconds; this leaves 10 of them for the last try to connect.
   */
  static final long RETRY_WINDOW_MS = 20_000;

  /** How long to wait after a lost reply before trying again. */
  static final long RETRY_WAIT_MS = 2_000;

  private final CookieJar jar;
  private final Transport transport;
  private final ServerConfig server;
  private final LongSupplier clock;
  private final Pause pause;
  private final List<Runnable> signedOutListeners = new CopyOnWriteArrayList<>();
  private final Object lock = new Object();
  private boolean refreshing;

  /** The last refresh token the server refused, or null. It stays in the jar after that. */
  private volatile String refusedToken;

  private Outcome lastOutcome = Outcome.TRANSIENT_FAILURE;

  /**
   * Builds an auth helper over a cookie store and a way to send requests.
   *
   * @param jar where the cookies live
   * @param transport sends the refresh
   * @param server where it is sent
   */
  public SessionAuth(CookieJar jar, Transport transport, ServerConfig server) {
    this(jar, transport, server, () -> System.nanoTime() / 1_000_000, Thread::sleep);
  }

  /**
   * Builds an auth helper with its own sense of time, for tests.
   *
   * @param jar where the cookies live
   * @param transport sends the refresh
   * @param server where it is sent
   * @param clock a time in milliseconds that only moves forward
   * @param pause waits between tries
   */
  SessionAuth(
      CookieJar jar, Transport transport, ServerConfig server, LongSupplier clock, Pause pause) {
    this.jar = jar;
    this.transport = transport;
    this.server = server;
    this.clock = clock;
    this.pause = pause;
  }

  /**
   * Calls the listener each time a refresh finds the login is gone.
   *
   * @param listener what to run
   */
  public void addSignedOutListener(Runnable listener) {
    signedOutListeners.add(listener);
  }

  /**
   * The {@code Cookie} header for a request to the server, or null when signed out.
   *
   * @return the header value, or null
   */
  public String accessCookies() {
    return jar.cookies(server.baseUrl());
  }

  /**
   * Whether there is a login to refresh. Looks for the refresh cookie by name, since other cookies
   * outlive a sign-out and the access cookie expires while still signed in. A token the server has
   * refused does not count: when the server ends a login, its cookie stays in the jar until the
   * next sign-in replaces it.
   *
   * @return true when the jar holds a refresh cookie that has not been refused
   */
  public boolean hasLogin() {
    String token = refreshToken(jar.cookies(server.refreshUrl()));

    return !token.isEmpty() && !token.equals(refusedToken);
  }

  /**
   * Gets a new access token. Blocks, so call it off the main thread. Callers arriving while a
   * refresh runs wait for it and get its result.
   *
   * @return how the refresh ended
   */
  public Outcome refresh() {
    synchronized (lock) {
      if (refreshing) {
        return awaitRunning();
      }

      refreshing = true;
    }

    Outcome outcome = Outcome.TRANSIENT_FAILURE;

    try {
      outcome = refreshUntilAnswered();
    } finally {
      synchronized (lock) {
        lastOutcome = outcome;
        refreshing = false;
        lock.notifyAll();
      }
    }

    if (outcome == Outcome.SIGNED_OUT) {
      signedOutListeners.forEach(Runnable::run);
    }

    return outcome;
  }

  /**
   * Waits for the refresh in progress and returns how it ended. Call holding the lock.
   *
   * @return the running refresh's result, or a transient failure if interrupted
   */
  private Outcome awaitRunning() {
    try {
      while (refreshing) {
        lock.wait();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();

      return Outcome.TRANSIENT_FAILURE;
    }

    return lastOutcome;
  }

  /**
   * Refreshes, trying again when the reply may have been lost. Each refresh uses up the token: if
   * the server handled it but its reply never arrived, only the old token is left here. The server
   * takes that one again for a short while and sends the same new token, but later it looks stolen
   * and the whole login is ended. So the retries happen now, not whenever a refresh is next needed.
   *
   * <p>When no try can have reached the server the token is still good, and this gives up at once.
   *
   * @return how it ended
   */
  private Outcome refreshUntilAnswered() {
    long giveUpAt = clock.getAsLong() + RETRY_WINDOW_MS;
    boolean mayHaveArrived = false;

    while (true) {
      try {
        return refreshOnce(true);
      } catch (IOException e) {
        mayHaveArrived = mayHaveArrived || !neverArrived(e);
      }

      if (!mayHaveArrived || clock.getAsLong() + RETRY_WAIT_MS > giveUpAt) {
        return Outcome.TRANSIENT_FAILURE;
      }

      try {
        pause.sleep(RETRY_WAIT_MS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();

        return Outcome.TRANSIENT_FAILURE;
      }
    }
  }

  /**
   * Whether a request failed before any of it could reach the server.
   *
   * @param failure why it failed
   * @return true when no connection was made; false when unsure
   */
  private static boolean neverArrived(IOException failure) {
    return failure instanceof UnknownHostException
        || failure instanceof ConnectException
        || failure instanceof NoRouteToHostException
        || failure instanceof SSLHandshakeException;
  }

  /**
   * Sends one refresh. A 401 is retried once if the cookie changed in the meantime: the web page
   * may have won the same rotation, and its new cookie is already in the jar. A token that is
   * refused for good is remembered for {@link #hasLogin}.
   *
   * @param mayRetry whether a changed cookie earns one more try
   * @return how it ended
   * @throws IOException when no answer came back
   */
  private Outcome refreshOnce(boolean mayRetry) throws IOException {
    String sent = jar.cookies(server.refreshUrl());

    if (sent == null || sent.isEmpty()) {
      return Outcome.SIGNED_OUT;
    }

    Reply reply = transport.send("POST", server.refreshUrl(), headersWith(sent));

    if (reply.status() == 401) {
      boolean changed = !Objects.equals(sent, jar.cookies(server.refreshUrl()));

      if (mayRetry && changed) {
        return refreshOnce(false);
      }

      refusedToken = refreshToken(sent);

      return Outcome.SIGNED_OUT;
    }

    if (reply.status() != 200 || reply.setCookies().isEmpty()) {
      return Outcome.TRANSIENT_FAILURE;
    }

    // Stored against the refresh URL, as a browser would: each cookie keeps its own path
    reply.setCookies().forEach(cookie -> jar.store(server.refreshUrl(), cookie));
    refusedToken = null;

    return Outcome.REFRESHED;
  }

  /**
   * Picks the refresh token out of a {@code Cookie} header. The rest is left out because the access
   * cookie in it can expire on its own, which would make the same login look like a new one.
   *
   * @param cookies the header value, or null
   * @return the refresh cookie with its name, or an empty string when there is none
   */
  private static String refreshToken(String cookies) {
    return cookies == null
        ? ""
        : Arrays.stream(cookies.split(";"))
            .map(String::trim)
            .filter(cookie -> cookie.contains("refresh_token="))
            .collect(Collectors.joining("; "));
  }

  /**
   * The refresh request's headers: the required marker plus the cookies read from the jar.
   *
   * @param cookies the cookie header value
   * @return the headers
   */
  private static Map<String, String> headersWith(String cookies) {
    return Map.of("X-Requested-With", "fetch", "Cookie", cookies);
  }
}
