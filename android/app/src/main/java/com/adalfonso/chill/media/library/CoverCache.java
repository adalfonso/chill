package com.adalfonso.chill.media.library;

import com.adalfonso.chill.media.auth.CookieJar;
import com.adalfonso.chill.media.auth.Reply;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.Transport;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Album covers kept as files, downloaded from the server the first time each one is asked for. A
 * cover is named after its album, so its picture can change; a copy older than {@link #MAX_AGE} is
 * downloaded again. Used by {@link CoverProvider}.
 */
final class CoverCache {

  /** How long a copy is used before it is downloaded again. */
  static final Duration MAX_AGE = Duration.ofDays(1);

  /** The names the server gives covers, such as 12.jpeg. Allows no way out of the folder. */
  private static final Pattern FILENAME = Pattern.compile("\\d+\\.(jpe?g|png|gif)");

  private final Path folder;
  private final CookieJar jar;
  private final Transport transport;
  private final ServerConfig server;
  private final LongSupplier clock;

  /**
   * Creates a cache over a folder, which is made when first needed.
   *
   * @param folder where the covers are kept
   * @param jar where the login's cookies are read
   * @param transport sends the downloads
   * @param server where covers come from
   * @param clock the current time in milliseconds
   */
  CoverCache(
      Path folder, CookieJar jar, Transport transport, ServerConfig server, LongSupplier clock) {
    this.folder = folder;
    this.jar = jar;
    this.transport = transport;
    this.server = server;
    this.clock = clock;
  }

  /**
   * Finds a cover, downloading it when there is no recent copy. When the download fails, an old
   * copy is better than none. Blocks, so call it off the main thread.
   *
   * @param filename the cover's server filename
   * @return the file holding the picture
   * @throws IOException when the name is not a cover's, or there is no copy and no download
   */
  Path get(String filename) throws IOException {
    if (filename == null || !FILENAME.matcher(filename).matches()) {
      throw new IOException("not a cover filename");
    }

    Path file = folder.resolve(filename);

    if (isRecent(file)) {
      return file;
    }

    try {
      download(filename, file);
    } catch (IOException e) {
      if (!Files.exists(file)) {
        throw e;
      }
    }

    return file;
  }

  /**
   * Whether there is a copy young enough to use as is.
   *
   * @param file where the copy would be
   * @return true when it exists and is younger than {@link #MAX_AGE}
   * @throws IOException when its age cannot be read
   */
  private boolean isRecent(Path file) throws IOException {
    return Files.exists(file)
        && clock.getAsLong() - Files.getLastModifiedTime(file).toMillis() < MAX_AGE.toMillis();
  }

  /**
   * Downloads a cover. It is written to a temporary file first and then renamed, so a reader never
   * sees half a picture, even when two downloads of the same cover overlap.
   *
   * <p>The login is sent as it is and never refreshed here: the list that names the cover was just
   * fetched with it, and a second refresher beside the service's could use up the same refresh
   * token.
   *
   * @param filename the cover's server filename
   * @param file where to put it
   * @throws IOException when the server does not send the picture or it cannot be written
   */
  private void download(String filename, Path file) throws IOException {
    String cookies = jar.cookies(server.baseUrl());
    Reply reply =
        transport.send(
            "GET",
            server.coverUrl(filename),
            cookies == null ? Map.of() : Map.of("Cookie", cookies));

    if (reply.status() != 200) {
      throw new IOException("cover request failed: " + reply.status());
    }

    Files.createDirectories(folder);
    Path temp = Files.createTempFile(folder, filename, ".tmp");

    try {
      Files.write(temp, reply.body());
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temp);
    }
  }
}
