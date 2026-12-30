import * as player from "@client/state/playerStore";
import { ClientSocketEvent } from "@common/SocketClientEvent";
import { getAppState } from "@client/state/AppState";

/**
 * Stop remote-controlling another Chill device
 *
 * The other device keeps playing; only the link to it ends. While linked, this
 * player's signals show what the other device is playing, so they are set to
 * paused as well. Otherwise it would go on claiming to play with no sound.
 * This avoids the store's `pause()`, which would pause a Chromecast when the
 * other device was casting. Does nothing when not controlling another device.
 */
export const disconnectRemote = (): void => {
  const { outgoing_connection, ws } = getAppState();

  if (!outgoing_connection.value) {
    return;
  }

  ws.emit(ClientSocketEvent.Disconnect, { to: outgoing_connection.value });
  player.audio.pause();
  player.is_playing.value = false;
  outgoing_connection.value = null;
};
