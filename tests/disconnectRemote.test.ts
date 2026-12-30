/** @vitest-environment jsdom */
// Read by a vi.mock factory as it runs, so vi.hoisted lifts it above the mocks
const mock_player = vi.hoisted(() => ({
  audio: { pause: vi.fn() },
  is_playing: { value: true },
}));
const mock_emit = vi.fn();
const mock_outgoing: { value: string | null } = { value: null };

vi.mock("../client/state/playerStore", () => mock_player);
vi.mock("../client/state/AppState", () => ({
  getAppState: () => ({
    outgoing_connection: mock_outgoing,
    ws: { emit: (...args: unknown[]) => mock_emit(...args) },
  }),
}));

import { disconnectRemote } from "../client/lib/disconnectRemote";

beforeEach(() => {
  mock_player.audio.pause.mockReset();
  mock_player.is_playing.value = true;
  mock_emit.mockReset();
});

describe("disconnectRemote", () => {
  it("tells the other device, clears the link and stops claiming to play", () => {
    mock_outgoing.value = "home-pc";

    disconnectRemote();

    expect(mock_emit).toHaveBeenCalledTimes(1);
    expect(mock_emit).toHaveBeenCalledWith("Disconnect", { to: "home-pc" });
    expect(mock_outgoing.value).toBeNull();
    expect(mock_player.audio.pause).toHaveBeenCalledTimes(1);
    expect(mock_player.is_playing.value).toBe(false);
  });

  it("does nothing when not controlling another device", () => {
    mock_outgoing.value = null;

    disconnectRemote();

    expect(mock_emit).not.toHaveBeenCalled();
    expect(mock_player.audio.pause).not.toHaveBeenCalled();
    expect(mock_player.is_playing.value).toBe(true);
  });
});
