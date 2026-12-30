package com.adalfonso.chill.media.auth;

import android.content.Context;
import com.getcapacitor.CapConfig;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Where the Chill server is: the same address the WebView loads. */
public final class ServerConfig {

  /** The path the refresh cookie is scoped to, and where refreshing happens. */
  public static final String REFRESH_PATH = "/auth/refresh";

  private final String baseUrl;

  /**
   * Uses an explicit address, with or without a trailing slash.
   *
   * @param baseUrl the server's address
   */
  public ServerConfig(String baseUrl) {
    this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
  }

  /**
   * Reads the address from the Capacitor config bundled with the app, which works with no Activity
   * running.
   *
   * @param context used to read the bundled config
   * @return the configured server
   */
  public static ServerConfig fromCapacitor(Context context) {
    return new ServerConfig(CapConfig.loadDefault(context).getServerUrl());
  }

  /**
   * The server's address, with no trailing slash.
   *
   * @return the address
   */
  public String baseUrl() {
    return baseUrl;
  }

  /**
   * The full URL for a path on the server such as "/api/v1/media/1/load".
   *
   * @param path a path starting with a slash
   * @return the full address
   */
  public String url(String path) {
    return baseUrl + path;
  }

  /**
   * Where a cover is, at the size the car shows.
   *
   * @param filename the cover's filename, such as 12.jpeg
   * @return the full address
   */
  public String coverUrl(String filename) {
    return url(
        "/api/v1/media/cover/" + URLEncoder.encode(filename, StandardCharsets.UTF_8) + "?size=256");
  }

  /**
   * Whether an address is on the Chill server. The login must only be sent to one that is.
   *
   * @param url the full address
   * @return true when it is Chill's
   */
  public boolean owns(String url) {
    return url.startsWith(baseUrl + "/");
  }

  /**
   * The refresh endpoint, whose URL the refresh cookie is read with.
   *
   * @return the full address
   */
  public String refreshUrl() {
    return url(REFRESH_PATH);
  }
}
