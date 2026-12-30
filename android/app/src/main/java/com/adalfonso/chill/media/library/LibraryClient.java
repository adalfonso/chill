package com.adalfonso.chill.media.library;

import com.adalfonso.chill.media.auth.AuthedHttp;
import com.adalfonso.chill.media.auth.Reply;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.LongFunction;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Asks the server's library routes (the same ones the web app uses) for what the car shows. Every
 * call blocks, so call it off the main thread, and fails with an IOException when the server
 * cannot answer.
 */
public final class LibraryClient {

  /** Most tracks fetched when queueing a whole album or playlist. */
  static final int MAX_QUEUE = 500;

  private static final String TRPC = "/api/v1/trpc/";
  private static final Pattern ALBUM_PATH = Pattern.compile("/album/(\\d+)$");
  private static final Pattern ARTIST_PATH = Pattern.compile("/artist/(\\d+)");

  private final AuthedHttp http;

  /**
   * Builds a client that asks through the given connection.
   *
   * @param http signs each request with the user's login
   */
  public LibraryClient(AuthedHttp http) {
    this.http = http;
  }

  /**
   * Fetches one page of the playlists.
   *
   * @param page which page, counting from 0
   * @param size how many per page
   * @return that page of playlists
   * @throws IOException when the server cannot answer
   */
  public List<Node> playlists(int page, int size) throws IOException {
    return fetchTiles("playlist.index", json("options", options(page, size, "[]")), "title", false, LibraryTree::playlistId);
  }

  /**
   * Fetches one page of all the albums.
   *
   * @param page which page, counting from 0
   * @param size how many per page
   * @return that page of albums, by title
   * @throws IOException when the server cannot answer
   */
  public List<Node> albums(int page, int size) throws IOException {
    return fetchTiles("album.getTiles", json("options", options(page, size, "[]")), "name", true, LibraryTree::albumId);
  }

  /**
   * Fetches one page of all the artists.
   *
   * @param page which page, counting from 0
   * @param size how many per page
   * @return that page of artists, by name
   * @throws IOException when the server cannot answer
   */
  public List<Node> artists(int page, int size) throws IOException {
    return fetchTiles("artist.getTiles", json("options", options(page, size, "[]")), "name", true, LibraryTree::artistId);
  }

  /**
   * Fetches one page of an artist's albums.
   *
   * @param artistId the artist
   * @param page which page, counting from 0
   * @param size how many per page
   * @return that page of one artist's albums
   * @throws IOException when the server cannot answer
   */
  public List<Node> artistAlbums(long artistId, int page, int size) throws IOException {
    return fetchTiles(
        "album.getTiles",
        json("filter", json("artist_id", artistId), "options", options(page, size, "[]")),
        "name",
        true,
        LibraryTree::albumId);
  }

  /**
   * Fetches an album's tracks, up to {@link #MAX_QUEUE} of them, to list or to play.
   *
   * @param albumId the album
   * @return an album's tracks in disc and track order, as the server sent them
   * @throws IOException when the server cannot answer
   */
  public List<String> albumTracks(long albumId) throws IOException {
    String order = "[{\"disc_number\":\"asc\"},{\"number\":\"asc\"}]";

    return fetchTracks("track.get", json("album_id", albumId, "options", options(0, MAX_QUEUE, order)));
  }

  /**
   * Fetches a playlist's tracks, up to {@link #MAX_QUEUE} of them, to list or to play.
   *
   * @param playlistId the playlist
   * @return a playlist's tracks in order, as the server sent them
   * @throws IOException when the server cannot answer
   */
  public List<String> playlistTracks(long playlistId) throws IOException {
    return fetchTracks("playlist.tracks", json("id", playlistId, "options", options(0, MAX_QUEUE, "[]")));
  }

  /**
   * Fetches random tracks, for "Shuffle all".
   *
   * @param count how many to pick
   * @return random tracks from the whole library, as the server sent them
   * @throws IOException when the server cannot answer
   */
  public List<String> randomTracks(int count) throws IOException {
    return fetchTracks("track.getRandomTracks", json("limit", count, "exclusions", new JSONArray()));
  }

  /**
   * Searches artists, albums and tracks. Tracks are shown as their album, because that is where the
   * server's search points them; the same album is listed once.
   *
   * @param query what the user typed
   * @param limit most results to ask for per kind
   * @return matching entries, each opening an artist or an album
   * @throws IOException when the server cannot answer
   */
  public List<Node> search(String query, int limit) throws IOException {
    JSONArray rows =
        fetchRows(
            "media.search",
            json(
                "query", query,
                "limit", limit,
                "types", new JSONArray(List.of("artist", "album", "track"))));
    Map<String, Node> found = new LinkedHashMap<>();

    try {
      for (int i = 0; i < rows.length(); i++) {
        JSONObject row = rows.getJSONObject(i);
        String id = searchId(row.getString("type"), row.optString("path", ""));

        if (id != null) {
          JSONArray display = row.optJSONArray("displayAs");
          String subtitle = display != null && display.length() > 1 ? display.optString(1, "") : "";

          found.putIfAbsent(
              id, new Node(id, row.optString("value", ""), subtitle, null, true, false));
        }
      }
    } catch (JSONException e) {
      throw new IOException("unreadable library answer", e);
    }

    return new ArrayList<>(found.values());
  }

  /**
   * Works out which list a search result opens from its site path ({@code /artist/1} or {@code
   * /artist/1/album/2}).
   *
   * @param type what kind of result it is
   * @param path its site path
   * @return the id of an artist or album, or null when the result has no place to open
   */
  private static String searchId(String type, String path) {
    Matcher album = ALBUM_PATH.matcher(path);

    if (!"artist".equals(type) && album.find()) {
      return LibraryTree.albumId(Long.parseLong(album.group(1)));
    }

    Matcher artist = ARTIST_PATH.matcher(path);

    return "artist".equals(type) && artist.matches()
        ? LibraryTree.artistId(Long.parseLong(artist.group(1)))
        : null;
  }

  /**
   * The server's pagination: media3's zero-based page and size become its {@code page} and {@code
   * limit}, with no extra offset.
   *
   * @param page media3's page
   * @param size how many per page
   * @param sort the sort order as a JSON array
   * @return the options object
   */
  private static JSONObject options(int page, int size, String sort) {
    try {
      return json("limit", size, "page", page, "offset", 0, "sort", new JSONArray(sort));
    } catch (JSONException e) {
      throw new IllegalArgumentException(e);
    }
  }

  /**
   * Builds a JSON object from alternating keys and values.
   *
   * @param pairs keys and values, alternating
   * @return the object
   */
  private static JSONObject json(Object... pairs) {
    JSONObject object = new JSONObject();

    try {
      for (int i = 0; i < pairs.length; i += 2) {
        object.put((String) pairs[i], pairs[i + 1]);
      }
    } catch (JSONException e) {
      throw new IllegalArgumentException(e);
    }

    return object;
  }

  /**
   * Reads a list of tiles (playlists, albums or artists) into entries.
   *
   * @param route the tRPC route
   * @param input its input
   * @param nameField the field holding each row's title
   * @param hasImage whether rows carry an {@code image} cover filename
   * @param idOf builds an entry's id from the row's id
   * @return one entry per row
   * @throws IOException when the server cannot answer
   */
  private List<Node> fetchTiles(
      String route, JSONObject input, String nameField, boolean hasImage, LongFunction<String> idOf)
      throws IOException {
    JSONArray rows = fetchRows(route, input);
    List<Node> nodes = new ArrayList<>();

    try {
      for (int i = 0; i < rows.length(); i++) {
        JSONObject row = rows.getJSONObject(i);
        String image = hasImage && !row.isNull("image") ? row.getString("image") : null;

        nodes.add(new Node(idOf.apply(row.getLong("id")), row.optString(nameField, ""), "", image, true, false));
      }
    } catch (JSONException e) {
      throw new IOException("unreadable library answer", e);
    }

    return nodes;
  }

  /**
   * Reads a list of tracks, keeping each exactly as sent.
   *
   * @param route the tRPC route
   * @param input its input
   * @return one JSON string per track
   * @throws IOException when the server cannot answer
   */
  private List<String> fetchTracks(String route, JSONObject input) throws IOException {
    JSONArray rows = fetchRows(route, input);
    List<String> tracks = new ArrayList<>();

    try {
      for (int i = 0; i < rows.length(); i++) {
        tracks.add(rows.getJSONObject(i).toString());
      }
    } catch (JSONException e) {
      throw new IOException("unreadable library answer", e);
    }

    return tracks;
  }

  /**
   * Calls a route and unwraps tRPC's {@code result.data} envelope.
   *
   * @param route the tRPC route
   * @param input its input
   * @return the rows in the answer
   * @throws IOException when the server errors or answers with something unreadable
   */
  private JSONArray fetchRows(String route, JSONObject input) throws IOException {
    String path = TRPC + route + "?input=" + URLEncoder.encode(input.toString(), StandardCharsets.UTF_8);
    Reply reply = http.get(path);

    if (reply.status() != 200) {
      throw new IOException("library request failed: " + reply.status());
    }

    try {
      return new JSONObject(reply.text()).getJSONObject("result").getJSONArray("data");
    } catch (JSONException e) {
      throw new IOException("unreadable library answer", e);
    }
  }
}
