package com.adalfonso.chill.media.auth;

import android.webkit.CookieManager;

/**
 * The cookie store the WebView uses, so the native service and the web page share one
 * login. Android's {@code CookieManager} returns a URL's cookies as bare name=value
 * pairs and only those whose path matches, which is why the refresh cookie must be read
 * with the refresh URL.
 */
public final class WebViewCookieJar implements CookieJar {

  /**
   * Reads a URL's cookies, HttpOnly ones included.
   *
   * @param url the address the cookies are for
   * @return the header value, or null
   */
  @Override
  public String cookies(String url) {
    return CookieManager.getInstance().getCookie(url);
  }

  /**
   * Saves the cookie and writes the store to disk so a restart keeps it.
   *
   * @param url the address that sent it
   * @param setCookie the whole header
   */
  @Override
  public void store(String url, String setCookie) {
    CookieManager manager = CookieManager.getInstance();

    manager.setCookie(url, setCookie);
    manager.flush();
  }
}
