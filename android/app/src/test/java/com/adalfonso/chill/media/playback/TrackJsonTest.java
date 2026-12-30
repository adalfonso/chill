package com.adalfonso.chill.media.playback;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class TrackJsonTest {

  @Test
  public void text_and_cover_are_read() throws Exception {
    TrackJson.Track track =
        TrackJson.parse(
            "{\"id\":7,\"title\":\"T\",\"artist\":\"A\",\"album\":\"B\",\"album_art_filename\":null}");

    assertEquals(7, track.id());
    assertEquals("T", track.title());
    assertEquals("A", track.artist());
    assertEquals("B", track.album());
    assertNull(track.artFilename());
  }
}
