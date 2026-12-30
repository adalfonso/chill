package com.adalfonso.chill.media.library;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import com.adalfonso.chill.media.auth.FakeJar;
import com.adalfonso.chill.media.auth.Reply;
import com.adalfonso.chill.media.auth.ServerConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class CoverCacheTest {

  private static final ServerConfig SERVER = new ServerConfig("https://chill.test");

  @Rule public final TemporaryFolder folder = new TemporaryFolder();

  private final FakeJar jar = new FakeJar();
  private final List<String> requests = new ArrayList<>();
  private final List<Map<String, String>> headers = new ArrayList<>();
  private Reply reply = Reply.of(200, "first", List.of());
  private long now = System.currentTimeMillis();
  private CoverCache covers;

  @Before
  public void setUp() {
    covers =
        new CoverCache(
            folder.getRoot().toPath().resolve("covers"),
            jar,
            (method, url, sent) -> {
              requests.add(url);
              headers.add(sent);

              if (reply == null) {
                throw new IOException("offline");
              }

              return reply;
            },
            SERVER,
            () -> now);
  }

  @Test
  public void a_cover_is_downloaded_with_the_login_once_and_then_reused() throws Exception {
    jar.byUrl.put("https://chill.test", "access_token=a");

    Path file = covers.get("12.jpeg");
    covers.get("12.jpeg");

    assertArrayEquals("first".getBytes(), Files.readAllBytes(file));
    assertEquals(List.of("https://chill.test/api/v1/media/cover/12.jpeg?size=256"), requests);
    assertEquals(Map.of("Cookie", "access_token=a"), headers.get(0));
    assertEquals("no temporary file is left", 1, file.getParent().toFile().list().length);
  }

  @Test
  public void an_old_copy_is_downloaded_again() throws Exception {
    covers.get("12.jpeg");
    now += CoverCache.MAX_AGE.toMillis() + 60_000;
    reply = Reply.of(200, "second", List.of());

    assertArrayEquals("second".getBytes(), Files.readAllBytes(covers.get("12.jpeg")));
  }

  @Test
  public void an_old_copy_is_kept_when_the_server_cannot_be_reached() throws Exception {
    covers.get("12.jpeg");
    now += CoverCache.MAX_AGE.toMillis() + 60_000;
    reply = null;

    assertArrayEquals("first".getBytes(), Files.readAllBytes(covers.get("12.jpeg")));
  }

  @Test
  public void a_refused_cover_is_an_error_and_is_not_kept() {
    reply = Reply.of(401, "no", List.of());

    assertThrows(IOException.class, () -> covers.get("12.jpeg"));
    assertThrows(IOException.class, () -> covers.get("12.jpeg"));
    assertEquals(2, requests.size());
  }

  @Test
  public void names_that_are_not_covers_are_refused_without_a_request() {
    for (String name : new String[] {null, "", "../queue.json", "12.jpeg/../x", "x.jpeg", "12.txt"}) {
      assertThrows(IOException.class, () -> covers.get(name));
    }

    assertEquals(List.of(), requests);
  }
}
