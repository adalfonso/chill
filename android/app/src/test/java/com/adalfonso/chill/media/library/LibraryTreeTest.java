package com.adalfonso.chill.media.library;

import static org.junit.Assert.assertEquals;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Collectors;
import org.junit.Test;

public class LibraryTreeTest {

  @Test
  public void the_root_lists_shuffle_playlists_albums_artists_in_order() {
    List<Node> root = LibraryTree.rootChildren(List.of("Shuffle all", "Playlists", "Albums", "Artists"));

    assertEquals(
        List.of("Shuffle all", "Playlists", "Albums", "Artists"),
        root.stream().map(Node::title).collect(Collectors.toList()));
    assertEquals(true, root.get(0).playable());
    assertEquals(true, root.get(1).browsable());
  }

  @Test
  public void a_track_id_remembers_its_list() {
    List<Node> nodes =
        LibraryTree.trackNodes(
            LibraryTree.albumId(5),
            List.of("{\"id\":10,\"title\":\"a\"}", "{\"id\":11,\"title\":\"b\"}"));

    assertEquals("album:5/track:10", nodes.get(0).id());
    assertEquals(
        new LibraryTree.Target(LibraryTree.Kind.TRACK_IN_ALBUM, 5, 11),
        LibraryTree.parse(nodes.get(1).id()));
  }

  @Test
  public void lists_and_playlist_tracks_parse() {
    assertEquals(LibraryTree.Kind.ALBUM_LIST, LibraryTree.parse("albums").kind());
    assertEquals(
        new LibraryTree.Target(LibraryTree.Kind.PLAYLIST, 3, -1), LibraryTree.parse("playlist:3"));
    assertEquals(
        new LibraryTree.Target(LibraryTree.Kind.TRACK_IN_PLAYLIST, 3, 9),
        LibraryTree.parse("playlist:3/track:9"));
  }

  @Test
  public void ids_that_are_not_ours_are_unknown() {
    assertEquals(LibraryTree.Kind.UNKNOWN, LibraryTree.parse("whatever").kind());
    assertEquals(LibraryTree.Kind.UNKNOWN, LibraryTree.parse("album:x").kind());
    assertEquals(LibraryTree.Kind.UNKNOWN, LibraryTree.parse("album:1/song:2").kind());
  }

  @Test
  public void an_unreadable_track_is_left_out() {
    assertEquals(1, LibraryTree.trackNodes("album:1", List.of("nope", "{\"id\":2}")).size());
  }

  @Test
  public void playback_starts_at_the_chosen_track() {
    assertEquals(2, LibraryTree.startIndex(List.of("4", "8", "15"), 15));
  }

  @Test
  public void a_track_no_longer_in_the_list_starts_at_the_top() {
    assertEquals(0, LibraryTree.startIndex(List.of("4", "8"), 99));
    assertEquals(0, LibraryTree.startIndex(List.of("4", "8"), -1));
  }

  @Test
  public void a_track_listed_twice_starts_at_its_first_copy() {
    assertEquals(1, LibraryTree.startIndex(List.of("4", "8", "15", "8"), 8));
  }

  @Test
  public void a_list_is_split_into_pages_with_no_repeats_or_gaps() {
    List<Integer> twelve = IntStream.range(0, 12).boxed().toList();

    assertEquals(twelve.subList(0, 10), LibraryTree.page(twelve, 0, 10));
    assertEquals(List.of(10, 11), LibraryTree.page(twelve, 1, 10));
    assertEquals(List.of(), LibraryTree.page(twelve, 2, 10));
  }

  @Test
  public void asking_for_everything_returns_the_whole_list() {
    List<Integer> all = IntStream.range(0, 500).boxed().toList();

    assertEquals(all, LibraryTree.page(all, 0, Integer.MAX_VALUE));
    assertEquals(List.of(), LibraryTree.page(all, Integer.MAX_VALUE, Integer.MAX_VALUE));
  }
}
