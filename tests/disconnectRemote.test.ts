/** @vitest-environment jsdom */
// Read by a vi.mock factory as it runs, so vi.hoisted lifts it above the mocks
const app_state = vi.hoisted(() => ({
  outgoing_connection: { value: null as string | null },
  incoming_connections: { value: [] },
  ws: { emit: vi.fn() },
}));

vi.mock("../client/state/AppState", () => ({ getAppState: () => app_state }));
vi.mock("../client/client", () => ({ api: {} }));
vi.mock("../client/lib/cast/CastSdk", () => ({ CastSdk: {} }));
vi.mock("../client/lib/auth/refresh", () => ({
  refresh: vi.fn(),
  maybeRefresh: vi.fn().mockResolvedValue(undefined),
}));

import * as player from "../client/state/playerStore";
import { disconnectRemote } from "../client/lib/disconnectRemote";
import { handleNativeCommand } from "../client/lib/native/handleNativeCommands";
import type { PlayableTrackWithIndex } from "../common/types";

const TRACK = {
  id: 7,
  title: "On the other device",
  duration: 200,
  _index: "0",
} as unknown as PlayableTrackWithIndex;

// jsdom cannot play audio, so these stand in for the real element's methods
const pause = vi
  .spyOn(HTMLMediaElement.prototype, "pause")
  .mockImplementation(() => {});
const play = vi
  .spyOn(HTMLMediaElement.prototype, "play")
  .mockResolvedValue(undefined);

beforeEach(() => {
  // What the phone holds after linking to a device that is casting a track
  player.replaceState({
    ...player.getSnapshot(),
    is_playing: true,
    is_casting: true,
    now_playing: TRACK,
    next_playing: TRACK,
    playlist: [TRACK, TRACK],
    index: 1,
    mobile_display_mode: player.MobileDisplayMode.Fullscreen,
  });
  app_state.ws.emit.mockReset();
  pause.mockClear();
  play.mockClear();
});

describe("disconnectRemote", () => {
  it("tells the other device and empties the player it was mirroring", () => {
    app_state.outgoing_connection.value = "home-pc";

    disconnectRemote();

    expect(app_state.ws.emit).toHaveBeenCalledTimes(1);
    expect(app_state.ws.emit).toHaveBeenCalledWith("Disconnect", {
      to: "home-pc",
    });
    expect(app_state.outgoing_connection.value).toBeNull();
    expect(pause).toHaveBeenCalledTimes(1);
    expect(player.getSnapshot()).toMatchObject({
      is_playing: false,
      is_casting: false,
      now_playing: null,
      next_playing: null,
      playlist: [],
      index: 0,
      mobile_display_mode: player.MobileDisplayMode.None,
    });
  });

  it("leaves nothing for the car's Play to start", () => {
    app_state.outgoing_connection.value = "home-pc";

    handleNativeCommand({ action: "disconnect_remote" });
    handleNativeCommand({ action: "play" });

    expect(play).not.toHaveBeenCalled();
    expect(player.is_playing.value).toBe(false);
  });

  it("does nothing when not controlling another device", () => {
    app_state.outgoing_connection.value = null;

    disconnectRemote();

    expect(app_state.ws.emit).not.toHaveBeenCalled();
    expect(pause).not.toHaveBeenCalled();
    expect(player.is_playing.value).toBe(true);
    expect(player.now_playing.value).toEqual(TRACK);
  });
});
