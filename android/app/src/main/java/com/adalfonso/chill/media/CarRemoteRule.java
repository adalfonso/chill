package com.adalfonso.chill.media;

/**
 * Keeps the phone from remote-controlling another Chill device while it is connected to a car. The
 * two would fight over what is playing, so the car wins: the web page is told to disconnect from
 * the other device. This is checked when the car connects and again on every report from the page,
 * so a remote connection that starts, or comes back after a page reload, during a drive is ended
 * too. Used by {@link ChillMediaService}.
 */
final class CarRemoteRule {

  private final MediaBridgeHub hub;
  private boolean inCar;

  /**
   * Creates the rule, assuming no car until told otherwise.
   *
   * @param hub where the page's state is read and the disconnect is sent
   */
  CarRemoteRule(MediaBridgeHub hub) {
    this.hub = hub;
  }

  /**
   * The phone connected to a car, or left it.
   *
   * @param connected whether it is connected now
   */
  void onCarConnection(boolean connected) {
    inCar = connected;
    enforce();
  }

  /** The web page reported its state. */
  void onPageState() {
    enforce();
  }

  /** Tells the page to disconnect when it is a remote while in a car. */
  private void enforce() {
    if (inCar && hub.state().remote) {
      hub.sendCommand(MirrorCommand.of(MirrorCommand.Action.DISCONNECT_REMOTE));
    }
  }
}
