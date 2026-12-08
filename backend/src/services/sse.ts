import { eq } from "drizzle-orm";
import { getDb } from "../db/client";
import { sessions } from "../db/schema";
import type { HouseholdContext } from "../auth/session";
import { subscribe, type HouseholdEvent } from "./events";

export const PING_INTERVAL_MS = 20_000;
/** A session counts as "connected" this long after the last heartbeat. */
const ACTIVE_GRACE_MS = 45_000;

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

export function formatEvent(event: string, data: unknown): string {
  return `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
}

/**
 * GET /v1/events: one SSE stream per device. While it is open the session
 * gets no push notifications (SPEC §5.5).
 */
export async function openEventStream(ctx: HouseholdContext, signal: AbortSignal): Promise<Response> {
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
      const unsubscribe = await subscribe(ctx.householdId, (e: HouseholdEvent) => send(formatEvent(e.type, e.data)));
      const streams = openStreams();
      streams.set(ctx.sessionId, (streams.get(ctx.sessionId) ?? 0) + 1);
      await markActive(ctx.sessionId, true);

      const ping = setInterval(() => {
        send(": ping\n\n");
        void markActive(ctx.sessionId, true);
      }, PING_INTERVAL_MS);

      function close() {
        if (closed) return;
        closed = true;
        clearInterval(ping);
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
