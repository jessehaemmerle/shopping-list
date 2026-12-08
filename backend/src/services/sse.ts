import { and, eq, gt } from "drizzle-orm";
import { getDb } from "../db/client";
import { householdMembers, sessions } from "../db/schema";
import type { HouseholdContext } from "../auth/session";
import { tooManyRequests } from "../lib/errors";
import { subscribe, type HouseholdEvent } from "./events";

export const PING_INTERVAL_MS = 20_000;
/** A session counts as "connected" this long after the last heartbeat. */
const ACTIVE_GRACE_MS = 45_000;
/** A device needs one stream; a few more cover reconnects that overlap the old stream. */
export const MAX_STREAMS_PER_SESSION = 3;

const encoder = new TextEncoder();
const globalForStreams = globalThis as unknown as { __einkaufStreams?: Map<string, number> };
const openStreams = () => (globalForStreams.__einkaufStreams ??= new Map());

async function markActive(sessionId: string, active: boolean): Promise<void> {
  await getDb()
    .update(sessions)
    .set({ sseActiveUntil: active ? new Date(Date.now() + ACTIVE_GRACE_MS) : null })
    .where(eq(sessions.id, sessionId))
    .catch(() => {});
}

/**
 * True while the session exists, has not expired and the user is still a
 * member of the household. Checked on every ping, so sign-out, account
 * deletion or leaving the household ends the stream within one interval.
 */
export async function streamStillAuthorized(ctx: HouseholdContext, now = new Date()): Promise<boolean> {
  try {
    const rows = await getDb()
      .select({ id: sessions.id })
      .from(sessions)
      .innerJoin(householdMembers, and(eq(householdMembers.userId, sessions.userId), eq(householdMembers.householdId, ctx.householdId)))
      .where(and(eq(sessions.id, ctx.sessionId), eq(sessions.userId, ctx.userId), gt(sessions.expiresAt, now)))
      .limit(1);
    return rows.length > 0;
  } catch {
    // A database hiccup is not a revocation; the next ping checks again.
    return true;
  }
}

export function formatEvent(event: string, data: unknown): string {
  return `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
}

/**
 * GET /v1/events: one SSE stream per device. While it is open the session
 * gets no push notifications (SPEC §5.5).
 */
export async function openEventStream(ctx: HouseholdContext, signal: AbortSignal): Promise<Response> {
  const streams = openStreams();
  if ((streams.get(ctx.sessionId) ?? 0) >= MAX_STREAMS_PER_SESSION) throw tooManyRequests(PING_INTERVAL_MS / 1000);
  // Reserve the slot now so parallel requests cannot pass the check together.
  streams.set(ctx.sessionId, (streams.get(ctx.sessionId) ?? 0) + 1);
  let cleanup: (() => void) | null = null;

  const stream = new ReadableStream<Uint8Array>({
    start: async (controller) => {
      let closed = false;
      const send = (chunk: string) => {
        if (closed) return;
        try {
          controller.enqueue(encoder.encode(chunk));
        } catch {
          close();
        }
      };
      let unsubscribe: () => void = () => {};
      const timer: { ping?: ReturnType<typeof setInterval> } = {};

      function close() {
        if (closed) return;
        closed = true;
        clearInterval(timer.ping);
        unsubscribe();
        const left = (streams.get(ctx.sessionId) ?? 1) - 1;
        if (left <= 0) {
          streams.delete(ctx.sessionId);
          void markActive(ctx.sessionId, false);
        } else streams.set(ctx.sessionId, left);
        try {
          controller.close();
        } catch {
          // already closed
        }
      }
      cleanup = close;
      if (signal.aborted) return close();
      signal.addEventListener("abort", close, { once: true });

      try {
        unsubscribe = await subscribe(ctx.householdId, (e: HouseholdEvent) => send(formatEvent(e.type, e.data)));
      } catch {
        return close();
      }
      if (closed) return unsubscribe();
      await markActive(ctx.sessionId, true);

      timer.ping = setInterval(() => {
        void (async () => {
          if (!(await streamStillAuthorized(ctx))) return close();
          send(": ping\n\n");
          void markActive(ctx.sessionId, true);
        })();
      }, PING_INTERVAL_MS);

      send("retry: 3000\n\n");
      send(formatEvent("ready", {}));
    },
    cancel: () => cleanup?.(),
  });

  return new Response(stream, {
    headers: {
      "content-type": "text/event-stream; charset=utf-8",
      "cache-control": "no-store, no-transform",
      connection: "keep-alive",
      "x-accel-buffering": "no",
    },
  });
}
