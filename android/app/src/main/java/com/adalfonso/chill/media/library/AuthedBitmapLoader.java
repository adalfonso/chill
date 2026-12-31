package com.adalfonso.chill.media.library;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import androidx.media3.common.util.BitmapLoader;
import androidx.media3.common.util.UnstableApi;
import com.adalfonso.chill.media.auth.AuthedHttp;
import com.adalfonso.chill.media.auth.Reply;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.google.common.util.concurrent.MoreExecutors;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Loads the playing track's cover for the car with the user's login. Android Auto's own fetch
 * carries no cookie, and the server can refuse covers without one. Only addresses on Chill's own
 * server are fetched, so the login is never sent anywhere else. Covers in lists come from {@link
 * CoverProvider} instead.
 */
@UnstableApi
public final class AuthedBitmapLoader implements BitmapLoader {

  /** Most covers loaded at once. */
  private static final int THREADS = 2;

  /** How long a thread with nothing to do is kept. */
  private static final long IDLE_SECONDS = 30;

  private final AuthedHttp http;
  private final ServerConfig server;
  private final ListeningExecutorService executor =
      MoreExecutors.listeningDecorator(threadsThatEnd());

  /**
   * Builds a loader for the covers of one server.
   *
   * @param http signs each request with the user's login
   * @param server tells which addresses belong to Chill
   */
  public AuthedBitmapLoader(AuthedHttp http, ServerConfig server) {
    this.http = http;
    this.server = server;
  }

  /**
   * Whether this loader handles a type.
   *
   * @param mimeType the type asked about
   * @return true for images
   */
  @Override
  public boolean supportsMimeType(String mimeType) {
    return mimeType.startsWith("image/");
  }

  /**
   * Decodes artwork that arrived as bytes, off the caller's thread.
   *
   * @param data the encoded image
   * @return the picture, or a failure when unreadable
   */
  @Override
  public ListenableFuture<Bitmap> decodeBitmap(byte[] data) {
    return executor.submit(() -> decode(data));
  }

  /**
   * Fetches and decodes a cover, off the caller's thread.
   *
   * @param uri the cover's address
   * @return the picture, or a failure
   */
  @Override
  public ListenableFuture<Bitmap> loadBitmap(Uri uri) {
    return executor.submit(() -> fetch(uri.toString()));
  }

  /**
   * Builds the threads covers load on. They end by themselves when idle, because nothing tells this
   * loader that the service using it has stopped. A cover asked for later starts a new one.
   *
   * @return the thread pool
   */
  private static ExecutorService threadsThatEnd() {
    ThreadPoolExecutor pool =
        new ThreadPoolExecutor(
            THREADS, THREADS, IDLE_SECONDS, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    pool.allowCoreThreadTimeOut(true);

    return pool;
  }

  /**
   * Downloads a cover with the login, only from Chill's own server.
   *
   * @param url the cover's full address
   * @return the picture
   * @throws IOException when the address is not Chill's, or the cover cannot be read
   */
  private Bitmap fetch(String url) throws IOException {
    if (!server.owns(url)) {
      throw new IOException("not a Chill address");
    }

    Reply reply = http.get(url.substring(server.baseUrl().length()));

    if (reply.status() != 200) {
      throw new IOException("cover request failed: " + reply.status());
    }

    return decode(reply.body());
  }

  /**
   * Turns image bytes into a picture.
   *
   * @param data the encoded image
   * @return the picture
   * @throws IOException when the bytes are not an image
   */
  private static Bitmap decode(byte[] data) throws IOException {
    Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);

    if (bitmap == null) {
      throw new IOException("unreadable image");
    }

    return bitmap;
  }
}
