package com.adalfonso.chill.media;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;

public class CarRemoteRuleTest {

  private final MediaBridgeHub hub = new MediaBridgeHub(() -> 0, Runnable::run);
  private final CarRemoteRule rule = new CarRemoteRule(hub);
  private final List<MirrorCommand.Action> sent = new ArrayList<>();

  @Before
  public void setUp() {
    hub.setCommandSink(command -> sent.add(command.action()));
    hub.addStateListener(rule::onPageState);
  }

  private static MirrorState state(boolean remote) {
    return new MirrorState.Builder()
        .track("1", "T", "A", "B", 1_000)
        .playback(true, false, 0)
        .remote(remote)
        .build();
  }

  @Test
  public void connecting_to_a_car_ends_a_remote_connection() {
    hub.publish(state(true));
    rule.onCarConnection(true);

    assertEquals(List.of(MirrorCommand.Action.DISCONNECT_REMOTE), sent);
  }

  @Test
  public void a_remote_connection_started_in_the_car_is_ended() {
    rule.onCarConnection(true);
    hub.publish(state(true));

    assertEquals(List.of(MirrorCommand.Action.DISCONNECT_REMOTE), sent);
  }

  @Test
  public void playing_on_the_phone_itself_is_left_alone_in_the_car() {
    rule.onCarConnection(true);
    hub.publish(state(false));

    assertEquals(List.of(), sent);
  }

  @Test
  public void remote_control_is_left_alone_without_a_car() {
    hub.publish(state(true));

    assertEquals(List.of(), sent);
  }

  @Test
  public void remote_control_is_allowed_again_after_leaving_the_car() {
    rule.onCarConnection(true);
    rule.onCarConnection(false);
    hub.publish(state(true));

    assertEquals(List.of(), sent);
  }
}
