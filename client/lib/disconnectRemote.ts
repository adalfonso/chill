import * as player from "@client/state/playerStore";
import { ClientSocketEvent } from "@common/SocketClientEvent";
import { getAppState } from "@client/state/AppState";

/**
 * Stop remote-controlling another Chill device
 *
 * The other device keeps playing; only the link to it ends. While linked, this
 * player's signals are a copy of the other device's, but its track was never
 * loaded here. So the player is emptied and hidden, as Stop does. Otherwise Play
 * would give silence or whatever this phone last loaded, and the car would not
 * resume its own saved queue. The copied casting flag is dropped too, since this
 * phone is not the one casting. Does nothing when not controlling another device.
 */
export const disconnectRemote = (): void => {
  const { outgoing_connection, ws } = getAppState();

  if (!outgoing_connection.value) {
    return;
  }

  ws.emit(ClientSocketEvent.Disconnect, { to: outgoing_connection.value });
  player.setMobileDisplayMode(player.MobileDisplayMode.None);
  player.clear();
  player.is_casting.value = false;
  outgoing_connection.value = null;
};
