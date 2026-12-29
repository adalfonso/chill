package com.adalfonso.chill.media.library;

import static org.junit.Assert.assertEquals;

import com.adalfonso.chill.media.auth.AuthedHttp;
import com.adalfonso.chill.media.auth.FakeJar;
import com.adalfonso.chill.media.auth.Reply;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import com.adalfonso.chill.media.auth.Transport;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

/**
 * Checks that the library client sends exactly the requests listed in {@code
 * tests/fixtures/androidLibraryRequests.json}. The web test {@code
 * tests/androidLibraryContract.test.ts} checks the same list against the server's real routes, so
 * together they catch a wrong route name or input. When adding a request, add it to the list.
 */
public class LibraryContractTest {

  private static final String PREFIX = "https://chill.test/api/v1/trpc/";

  private final List<String> urls = new ArrayList<>();

  @Test
  public void the_client_sends_exactly_the_listed_requests() throws Exception {
    LibraryClient client = client();

    // Same order and values as the list
    client.playlists(2, 50);
    client.albums(2, 50);
    client.artists(2, 50);
    client.artistAlbums(3, 2, 50);
    client.albumTracks(7);
    client.playlistTracks(5);
    client.randomTracks(50);
    client.search("love", 20);

    JSONArray listed = listedRequests();
    assertEquals(listed.length(), urls.size());

    for (int i = 0; i < urls.size(); i++) {
      JSONObject expected = listed.getJSONObject(i);
      String[] sent = urls.get(i).split("\\?input=");
      JSONObject input = new JSONObject(URLDecoder.decode(sent[1], StandardCharsets.UTF_8));

      assertEquals(PREFIX + expected.getString("route"), sent[0]);
      assertEquals(
          expected.getString("call"), plain(expected.getJSONObject("input")), plain(input));
    }
  }

  /** A signed-in client whose requests are recorded and answered with an empty list. */
  private LibraryClient client() {
    ServerConfig server = new ServerConfig("https://chill.test");
    FakeJar jar = new FakeJar();
    jar.byUrl.put("https://chill.test", "access=a");
    Transport transport =
        (method, url, headers) -> {
          urls.add(url);

          return Reply.of(200, "{\"result\":{\"data\":[]}}", List.of());
        };

    return new LibraryClient(
        new AuthedHttp(new SessionAuth(jar, transport, server), transport, server));
  }

  /** Copies JSON into plain maps and lists, which compare by content whatever the key order. */
  private static Object plain(Object json) throws JSONException {
    if (json instanceof JSONObject object) {
      Map<String, Object> map = new HashMap<>();

      for (Iterator<String> keys = object.keys(); keys.hasNext(); ) {
        String key = keys.next();
        map.put(key, plain(object.get(key)));
      }

      return map;
    }

    if (json instanceof JSONArray array) {
      List<Object> list = new ArrayList<>();

      for (int i = 0; i < array.length(); i++) {
        list.add(plain(array.get(i)));
      }

      return list;
    }

    return json;
  }

  /** Reads the shared list, which Gradle puts on the test classpath. */
  private static JSONArray listedRequests() throws IOException, JSONException {
    try (InputStream file =
        LibraryContractTest.class.getResourceAsStream("/androidLibraryRequests.json")) {
      return new JSONArray(new String(file.readAllBytes(), StandardCharsets.UTF_8));
    }
  }
}
