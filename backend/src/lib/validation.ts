import { z } from "zod";
import { CATEGORIES } from "../services/categories";

/** zod schemas mirroring openapi/openapi.yaml request bodies and parameters. */

export const category = z.enum(CATEGORIES);
export const platform = z.enum(["ios", "android", "web"]);
const trimmed = (min: number, max: number) =>
  z
    .string()
    .max(max * 2)
    .transform((s) => s.replace(/\s+/g, " ").trim())
    .pipe(z.string().min(min).max(max));

export const signUpBody = z.strictObject({
  email: z.email().max(254),
  password: z.string().min(8).max(128),
  name: trimmed(1, 100),
  platform,
  device_name: z.string().max(100).optional(),
});

export const signInBody = z.strictObject({
  email: z.email().max(254),
  password: z.string().min(1).max(128),
  platform,
  device_name: z.string().max(100).optional(),
});

export const createHouseholdBody = z.strictObject({ name: trimmed(1, 100) });
export const joinHouseholdBody = z.strictObject({ code: z.string().min(8).max(20) });

export const createListBody = z.strictObject({ name: trimmed(1, 100) });
export const updateListBody = z.strictObject({
  name: trimmed(1, 100).optional(),
  position: z.int().min(0).max(1000).optional(),
  is_default: z.literal(true).optional(),
});

export const createItemBody = z.strictObject({
  name: trimmed(1, 200),
  quantity: z.int().min(1).max(999).optional(),
  category: category.optional(),
});

export const updateItemBody = z.strictObject({
  version: z.int().min(1),
  status: z.enum(["open", "checked"]).optional(),
  quantity: z.int().min(1).max(999).optional(),
  name: trimmed(1, 200).optional(),
  category: category.optional(),
});

export const scanBatchBody = z.strictObject({
  events: z
    .array(
      z.strictObject({
        client_event_id: z.uuid(),
        ean: z.string().min(1).max(32),
        mode: z.enum(["add", "remove"]),
        quantity: z.int().min(1).max(99),
        scanned_at: z.iso.datetime({ offset: true }),
        list_id: z.uuid().optional(),
      }),
    )
    .min(1)
    .max(100),
});

export const productOverrideBody = z.strictObject({ name: trimmed(1, 200), category: category.optional() });

/** APNs tokens are hex, FCM tokens use [A-Za-z0-9_:-] (openapi.yaml `PushTokenRequest.token`). */
const pushToken = z.string().min(8).max(4096).regex(/^[A-Za-z0-9_:-]+$/);
export const pushTokenBody = z.strictObject({ platform: z.enum(["apns", "fcm"]), token: pushToken });
export const deletePushTokenBody = z.strictObject({ token: pushToken });

export const idParams = z.object({ id: z.uuid() });
export const eanParams = z.object({ ean: z.string().regex(/^[0-9]{6,14}$/) });

export const itemsQuery = z.object({ since: z.string().max(40).optional() });
export const historyQuery = z.object({ limit: z.coerce.number().int().min(1).max(50).default(50) });
export const suggestionsQuery = z.object({ q: z.string().trim().min(1).max(100) });
