package com.adalfonso.chill.media;

import java.util.Locale;

/**
 * A command for the web player: a button press from the car, or the app's own request to stop
 * remote-controlling another device.
 *
 * @param action what the car asked for
 * @param positionSeconds the target position; only used for a seek
 */
public record MirrorCommand(Action action, double positionSeconds) {

  /** What the phone's player can be asked to do. */
  public enum Action {
    PLAY,
    PAUSE,
    NEXT,
    PREVIOUS,
    SEEK,
    /** Stop remote-controlling another Chill device. */
    DISCONNECT_REMOTE;

    /** The lowercase name the web page knows this action by, such as {@code pause}. */
    public String wireName() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /** A command with no position, such as pause. */
  public static MirrorCommand of(Action action) {
    return new MirrorCommand(action, 0);
  }

  /** A seek to a position given in milliseconds. */
  public static MirrorCommand seek(long positionMs) {
    return new MirrorCommand(Action.SEEK, positionMs / 1000.0);
  }
}
