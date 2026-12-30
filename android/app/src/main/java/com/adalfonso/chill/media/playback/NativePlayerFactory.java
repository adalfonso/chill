package com.adalfonso.chill.media.playback;

import android.content.Context;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.ResolvingDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import com.adalfonso.chill.media.auth.ServerConfig;
import com.adalfonso.chill.media.auth.SessionAuth;
import java.io.IOException;
import java.util.Map;

/** Builds the player that streams music from the server. */
@UnstableApi
public final class NativePlayerFactory {

  /**
   * How long the server may stay silent before a stream counts as failed. A song that has to be
   * converted first sends nothing until all of it is converted, which can outlast the library's 8
   * seconds, and every retry starts another conversion. The limit also decides how soon a
   * connection that dies mid-song is replaced, so it stays under the 50 seconds of music the
   * player keeps ready.
   */
  private static final int READ_TIMEOUT_MS = 40_000;

  /** Holds only static methods, so it is never created. */
  private NativePlayerFactory() {}

  /**
   * Creates a player for music: it asks for audio focus, pauses when headphones come out, and
   * keeps the network awake while playing. It streams only from the Chill server, with the user's
   * login, and waits up to {@link #READ_TIMEOUT_MS} for a song the server has to convert first.
   *
   * @param context the app context
   * @param auth where the access cookie comes from
   * @param server the only server it may stream from
   * @return the player; it queues items so the next track is prepared ahead of time
   */
  public static ExoPlayer create(Context context, SessionAuth auth, ServerConfig server) {
    DataSource.Factory authed =
        new ResolvingDataSource.Factory(
            new DefaultHttpDataSource.Factory().setReadTimeoutMs(READ_TIMEOUT_MS),
            spec -> withLogin(spec, auth, server));

    return new ExoPlayer.Builder(context)
        .setMediaSourceFactory(new DefaultMediaSourceFactory(authed))
        .setAudioAttributes(
            new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build();
  }

  /**
   * Adds the current access cookie to a request, read fresh each time so a refreshed one is picked
   * up. A request to any other server is refused, so the login is never sent there.
   *
   * @param spec the request
   * @param auth where the access cookie comes from
   * @param server the only server allowed
   * @return the request with the cookie, or unchanged when there is none
   * @throws IOException when the address is not Chill's
   */
  static DataSpec withLogin(DataSpec spec, SessionAuth auth, ServerConfig server)
      throws IOException {
    if (!server.owns(spec.uri.toString())) {
      throw new IOException("not a Chill address");
    }

    String cookies = auth.accessCookies();

    return cookies == null ? spec : spec.withAdditionalHeaders(Map.of("Cookie", cookies));
  }
}
