"use server";

import { headers } from "next/headers";
import { redirect } from "next/navigation";
import { z } from "zod";
import { requireHousehold } from "../auth/session";
import { ApiError } from "../lib/errors";
import { clientIp } from "../lib/http";
import { consumeLoginAttempt } from "../lib/rate-limit";
import { signIn, signOut } from "../services/accounts";
import { updateItem } from "../services/items";
import { clearSessionCookie, setSessionCookie, webSession } from "./session";

/** `email` is sent back so the field keeps its value after React resets the form. */
export type SignInState = { error: "credentials" | "rate_limited" | null; email?: string };

const signInForm = z.object({ email: z.email().max(254), password: z.string().min(1).max(128) });

export async function signInAction(_prev: SignInState, form: FormData): Promise<SignInState> {
  const h = await headers();
  const email = String(form.get("email") ?? "").slice(0, 254);
  try {
    consumeLoginAttempt(clientIp(h));
  } catch {
    return { error: "rate_limited", email };
  }
  const parsed = signInForm.safeParse({ email, password: form.get("password") });
  if (!parsed.success) return { error: "credentials", email };
  try {
    const result = await signIn({ ...parsed.data, platform: "web", device_name: "Browser" }, { userAgent: h.get("user-agent") });
    await setSessionCookie(result.token);
  } catch (err) {
    if (err instanceof ApiError && err.status === 429) return { error: "rate_limited", email };
    if (err instanceof ApiError && (err.status === 401 || err.status === 400)) return { error: "credentials", email };
    throw err;
  }
  redirect("/liste");
}

export async function signOutAction(): Promise<void> {
  const session = await webSession();
  if (session) await signOut(session);
  await clearSessionCookie();
  redirect("/anmelden");
}

const toggleForm = z.object({ id: z.uuid(), version: z.coerce.number().int().min(1), status: z.enum(["open", "checked"]), list: z.uuid().optional() });

/** Check / uncheck in the browser. On a version conflict "checked" wins (SPEC §5.4). */
export async function toggleItemAction(form: FormData): Promise<void> {
  const session = await webSession();
  if (!session) redirect("/anmelden");
  const input = toggleForm.parse({ id: form.get("id"), version: form.get("version"), status: form.get("status"), list: form.get("list") || undefined });
  const ctx = requireHousehold(session);
  try {
    await updateItem(ctx, input.id, { version: input.version, status: input.status });
  } catch (err) {
    if (!(err instanceof ApiError) || (err.status !== 409 && err.status !== 404)) throw err;
    const current = err.extra?.item as { version: number; status: string } | undefined;
    if (input.status === "checked" && current && current.status !== "checked") {
      await updateItem(ctx, input.id, { version: current.version, status: "checked" });
    }
  }
  redirect(input.list ? `/liste?list=${input.list}` : "/liste");
}
