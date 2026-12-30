package com.adalfonso.chill.media.auth;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ServerConfigTest {

  private final ServerConfig server = new ServerConfig("https://chill.test");

  @Test
  public void an_address_on_the_server_is_owned() {
    assertTrue(server.owns(server.url("/api/v1/media/1/load")));
  }

  @Test
  public void other_and_lookalike_addresses_are_not_owned() {
    assertFalse(server.owns("https://evil.test/api/v1/media/1/load"));
    assertFalse(server.owns("https://chill.test.evil.test/x"));
    assertFalse(server.owns("https://chill.test@evil.test/x"));
    assertFalse(server.owns("https://chill.test:8443/x"));
    assertFalse(server.owns("http://chill.test/x"));
  }
}
