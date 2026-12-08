import { env } from "../lib/env";
import { ApnsClient, apnsConfigFromEnv } from "./push/apns";
import { dispatchPushes } from "./push/dispatcher";
import { FcmClient, fcmConfigFromEnv } from "./push/fcm";
import { DirectPushSender } from "./push/sender";
import { processRefreshJobs } from "./products";
import { runMaintenance } from "./maintenance";

/** In-process background jobs, started from instrumentation.ts. */

type Job = { name: string; everyMs: number; run: () => Promise<unknown> };
const globalForJobs = globalThis as unknown as { __einkaufJobs?: NodeJS.Timeout[] };

export function startJobs(): void {
  if (!env().JOBS_ENABLED || globalForJobs.__einkaufJobs) return;
  const apns = apnsConfigFromEnv();
  const fcm = fcmConfigFromEnv();
  const sender = new DirectPushSender(apns ? new ApnsClient(apns) : null, fcm ? new FcmClient(fcm) : null);

  const jobs: Job[] = [
    { name: "push", everyMs: 10_000, run: () => dispatchPushes(sender) },
    { name: "off-refresh", everyMs: 30_000, run: () => processRefreshJobs() },
    { name: "maintenance", everyMs: 60 * 60_000, run: () => runMaintenance() },
  ];
  globalForJobs.__einkaufJobs = jobs.map((job) => {
    let running = false;
    const tick = async () => {
      if (running) return;
      running = true;
      try {
        await job.run();
      } catch (err) {
        console.error(`[jobs] ${job.name} failed`, err);
      } finally {
        running = false;
      }
    };
    const timer = setInterval(tick, job.everyMs);
    timer.unref();
    return timer;
  });
  console.info(`[jobs] started (apns: ${apns ? "on" : "off"}, fcm: ${fcm ? "on" : "off"})`);
}

export function stopJobs(): void {
  for (const t of globalForJobs.__einkaufJobs ?? []) clearInterval(t);
  globalForJobs.__einkaufJobs = undefined;
}
