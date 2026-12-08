import { lt } from "drizzle-orm";
import { getDb } from "../db/client";
import { deletedListItems, householdInvites, pendingPushItems, scanEvents, sessions } from "../db/schema";
import { TOMBSTONE_RETENTION_DAYS } from "./items";

export const SCAN_RETENTION_DAYS = 90;
const DAY = 86_400_000;

/** Daily housekeeping: scan history after 90 days (SPEC §8), tombstones, expired data. */
export async function runMaintenance(now = new Date()) {
  const db = getDb();
  const ago = (days: number) => new Date(now.getTime() - days * DAY);
  const scans = await db.delete(scanEvents).where(lt(scanEvents.createdAt, ago(SCAN_RETENTION_DAYS))).returning({ id: scanEvents.id });
  const tombstones = await db.delete(deletedListItems).where(lt(deletedListItems.deletedAt, ago(TOMBSTONE_RETENTION_DAYS))).returning({ id: deletedListItems.id });
  const invites = await db.delete(householdInvites).where(lt(householdInvites.expiresAt, ago(30))).returning({ id: householdInvites.id });
  const expiredSessions = await db.delete(sessions).where(lt(sessions.expiresAt, now)).returning({ id: sessions.id });
  await db.delete(pendingPushItems).where(lt(pendingPushItems.createdAt, ago(1)));
  return { scans: scans.length, tombstones: tombstones.length, invites: invites.length, sessions: expiredSessions.length };
}
