/** @vitest-environment jsdom */
const mock_pause = vi.fn();
const mock_play = vi.fn();
const mock_next = vi.fn();
const mock_previous = vi.fn();
const mock_seek = vi.fn();
const mock_disconnect = vi.fn();
// Read by a vi.mock factory as it runs, so it must exist before the hoisted
// vi.mock calls: vi.hoisted lifts it above them.
const mock_now_playing = vi.hoisted(
  (): { value: { duration: number } | null } => ({ value: null }),
);
const mock_on_command = vi.fn();

vi.mock("../client/hooks/usePause", () => ({ usePause: () => mock_pause }));
vi.mock("../client/hooks/usePlay", () => ({ usePlay: () => mock_play }));
vi.mock("../client/hooks/useNext", () => ({ useNext: () => mock_next }));
vi.mock("../client/hooks/usePrevious", () => ({
  usePrevious: () => mock_previous,
}));
vi.mock("../client/state/playerStore", () => ({
  now_playing: mock_now_playing,
  seek: (...args: unknown[]) => mock_seek(...args),
}));
vi.mock("../client/lib/disconnectRemote", () => ({
  disconnectRemote: () => mock_disconnect(),
}));
vi.mock("../client/lib/native/mediaBridge", () => ({
  onNativeCommand: (...args: unknown[]) => mock_on_command(...args),
}));

import {
  handleNativeCommand,
  startNativeCommands,
} from "../client/lib/native/handleNativeCommands";

beforeEach(() => {
  [
    mock_pause,
    mock_play,
    mock_next,
    mock_previous,
    mock_seek,
    mock_disconnect,
  ].forEach((fn) => fn.mockReset());
  mock_now_playing.value = { duration: 120 };
});

describe("handleNativeCommand", () => {
  it("pause from the car pauses the phone player once", () => {
    handleNativeCommand({ action: "pause" });

    expect(mock_pause).toHaveBeenCalledTimes(1);
  });

  it("play from the car resumes the phone player", () => {
    handleNativeCommand({ action: "play" });

    expect(mock_play).toHaveBeenCalledWith({});
  });

  it("next and previous call the matching player functions", () => {
    handleNativeCommand({ action: "next" });
    handleNativeCommand({ action: "previous" });

    expect(mock_next).toHaveBeenCalledTimes(1);
    expect(mock_previous).toHaveBeenCalledTimes(1);
  });

  it("seeks 30 seconds into a 120 second track as 25 percent", () => {
    handleNativeCommand({ action: "seek", position_s: 30 });

    expect(mock_seek).toHaveBeenCalledWith(0.25);
  });

  it("clamps a seek past the end of the track to 100 percent", () => {
    handleNativeCommand({ action: "seek", position_s: 500 });

    expect(mock_seek).toHaveBeenCalledWith(1);
  });

  it("seeks correctly when the duration arrives as a numeric string", () => {
    mock_now_playing.value = { duration: "120" } as never;

    handleNativeCommand({ action: "seek", position_s: 30 });

    expect(mock_seek).toHaveBeenCalledWith(0.25);
  });

  it("ignores a seek on a track with no usable duration", () => {
    mock_now_playing.value = { duration: 0 };
    handleNativeCommand({ action: "seek", position_s: 10 });

    mock_now_playing.value = { duration: Number.NaN };
    handleNativeCommand({ action: "seek", position_s: 10 });

    expect(mock_seek).not.toHaveBeenCalled();
  });

  it("ignores a seek with no position", () => {
    handleNativeCommand({ action: "seek" });

    expect(mock_seek).not.toHaveBeenCalled();
  });

  it("disconnects from the other device, even with no track", () => {
    mock_now_playing.value = null;

    handleNativeCommand({ action: "disconnect_remote" });

    expect(mock_disconnect).toHaveBeenCalledTimes(1);
    expect(mock_pause).not.toHaveBeenCalled();
  });

  it("ignores an unknown action", () => {
    handleNativeCommand({ action: "explode" } as never);

    expect(mock_pause).not.toHaveBeenCalled();
    expect(mock_play).not.toHaveBeenCalled();
  });

  it("does nothing and does not throw when no track is current", () => {
    mock_now_playing.value = null;

    expect(() => {
      handleNativeCommand({ action: "pause" });
      handleNativeCommand({ action: "seek", position_s: 10 });
    }).not.toThrow();

    expect(mock_pause).not.toHaveBeenCalled();
    expect(mock_seek).not.toHaveBeenCalled();
  });
});

describe("startNativeCommands", () => {
  it("subscribes the command handler to the bridge and returns its unsubscribe", () => {
    const unsubscribe = vi.fn();
    mock_on_command.mockReturnValue(unsubscribe);

    const stop = startNativeCommands();

    expect(mock_on_command).toHaveBeenCalledWith(handleNativeCommand);
    expect(stop).toBe(unsubscribe);
  });
});
