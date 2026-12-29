/** @vitest-environment node */
import type { ZodType } from "zod";
import { api_router } from "@server/trpc";
import requests from "./fixtures/androidLibraryRequests.json";

/**
 * Checks the Android app's library requests against the server's real router
 *
 * The Android client builds its tRPC requests by hand, so no shared type catches
 * a renamed route or a changed input. The fixture lists every request it makes.
 * `LibraryContractTest.java` proves the client sends exactly those, and this file
 * proves the server accepts them.
 *
 * Not covered: the shape of the answers, and anything needing a real server.
 */

vi.mock("@server/lib/data/db", () => ({ db: {} }));

type QueryProcedure = { _def: { type: string; inputs: ZodType[] } };

const procedures = api_router._def.procedures as unknown as Record<
  string,
  QueryProcedure | undefined
>;

describe("Android library requests", () => {
  it.each(requests)("$call: $route is a query", ({ route }) => {
    expect(procedures[route]?._def.type).toBe("query");
  });

  // Zod drops unknown keys silently, so parsing alone would accept a misspelled
  // filter; the parsed value must still hold everything that was sent
  it.each(requests)("$call: $route accepts the input", ({ route, input }) => {
    const [schema] = procedures[route]?._def.inputs ?? [];

    expect(schema?.parse(structuredClone(input))).toMatchObject(input);
  });
});
