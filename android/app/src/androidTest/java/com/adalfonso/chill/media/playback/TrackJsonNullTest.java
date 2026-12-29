package com.adalfonso.chill.media.playback;

import static org.junit.Assert.assertEquals;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Runs on a device because Android's own org.json reads a JSON null as the text "null", which the
 * library the unit tests use does not.
 */
@RunWith(AndroidJUnit4.class)
public class TrackJsonNullTest {

  @Test
  public void missing_tags_sent_as_null_read_as_unknown() throws Exception {
    TrackJson.Track track =
        TrackJson.parse("{\"id\":1,\"title\":null,\"artist\":null,\"album\":null}");

    assertEquals("Unknown Title", track.title());
    assertEquals("Unknown Artist", track.artist());
    assertEquals("Unknown Album", track.album());
  }
}
