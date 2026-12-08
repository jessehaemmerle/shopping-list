import { sql } from "drizzle-orm";
import {
  boolean,
  check,
  customType,
  index,
  integer,
  jsonb,
  pgEnum,
  pgTable,
  primaryKey,
  text,
  timestamp,
  uniqueIndex,
  uuid,
} from "drizzle-orm/pg-core";
import { uuidv7 } from "../lib/uuid";

/**
 * Database schema (SPEC §4). All IDs are UUID v7, all times timestamptz (UTC).
 * Tables managed by Better Auth: users, sessions, accounts, verifications.
 */

const tz = (name: string) => timestamp(name, { withTimezone: true, mode: "date" });
const createdAt = () => tz("created_at").notNull().defaultNow();
const updatedAt = () =>
  tz("updated_at")
    .notNull()
    .defaultNow()
    .$onUpdate(() => new Date());
const id = () => uuid("id").primaryKey().$defaultFn(uuidv7);

/** PostgreSQL 64-bit transaction id, used as a commit-safe delta-sync cursor. */
const xid8 = customType<{ data: string; driverData: string }>({
  dataType: () => "xid8",
});

export const platformEnum = pgEnum("platform", ["ios", "android", "web"]);
export const roleEnum = pgEnum("household_role", ["owner", "member"]);
export const itemStatusEnum = pgEnum("item_status", ["open", "checked"]);
export const scanModeEnum = pgEnum("scan_mode", ["add", "remove"]);
export const productSourceEnum = pgEnum("product_source", ["off", "none"]);
export const pushPlatformEnum = pgEnum("push_platform", ["apns", "fcm"]);
export const categoryEnum = pgEnum("category", [
  "obst_gemuese",
  "brot_backwaren",
  "milchprodukte",
  "fleisch_fisch",
  "tiefkuehl",
  "vorrat",
  "getraenke",
  "suesses_snacks",
  "drogerie",
  "sonstiges",
]);

// ---------------------------------------------------------------------------
// Better Auth tables. Property names are Better Auth field names.
// ---------------------------------------------------------------------------

export const users = pgTable(
  "users",
  {
    id: id(),
    email: text("email").notNull(),
    name: text("name").notNull(),
    emailVerified: boolean("email_verified").notNull().default(false),
    image: text("image"),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [
    uniqueIndex("users_email_key").on(t.email),
    check("users_email_lowercase", sql`${t.email} = lower(${t.email})`),
  ],
);

export const sessions = pgTable(
  "sessions",
  {
    id: id(),
    userId: uuid("user_id")
      .notNull()
      .references(() => users.id, { onDelete: "cascade" }),
    /** SHA-256 of the bearer token (base64url). The plain token is never stored. */
    token: text("token_hash").notNull(),
    expiresAt: tz("expires_at").notNull(),
    ipAddress: text("ip_address"),
    userAgent: text("user_agent"),
    deviceName: text("device_name"),
    platform: platformEnum("platform").notNull().default("web"),
    lastUsedAt: tz("last_used_at"),
    /** Set while the device holds an open SSE stream (renewed by heartbeat). */
    sseActiveUntil: tz("sse_active_until"),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [uniqueIndex("sessions_token_hash_key").on(t.token), index("sessions_user_idx").on(t.userId)],
);

export const accounts = pgTable(
  "accounts",
  {
    id: id(),
    userId: uuid("user_id")
      .notNull()
      .references(() => users.id, { onDelete: "cascade" }),
    accountId: text("account_id").notNull(),
    providerId: text("provider_id").notNull(),
    accessToken: text("access_token"),
    refreshToken: text("refresh_token"),
    idToken: text("id_token"),
    accessTokenExpiresAt: tz("access_token_expires_at"),
    refreshTokenExpiresAt: tz("refresh_token_expires_at"),
    scope: text("scope"),
    /** Password hash (scrypt), managed by Better Auth. */
    password: text("password"),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [index("accounts_user_idx").on(t.userId)],
);

export const verifications = pgTable("verifications", {
  id: id(),
  identifier: text("identifier").notNull(),
  value: text("value").notNull(),
  expiresAt: tz("expires_at").notNull(),
  createdAt: createdAt(),
  updatedAt: updatedAt(),
});

// ---------------------------------------------------------------------------
// Households
// ---------------------------------------------------------------------------

export const households = pgTable("households", {
  id: id(),
  name: text("name").notNull(),
  createdAt: createdAt(),
  updatedAt: updatedAt(),
});

export const householdMembers = pgTable(
  "household_members",
  {
    householdId: uuid("household_id")
      .notNull()
      .references(() => households.id, { onDelete: "cascade" }),
    userId: uuid("user_id")
      .notNull()
      .references(() => users.id, { onDelete: "cascade" }),
    role: roleEnum("role").notNull(),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [
    primaryKey({ columns: [t.householdId, t.userId] }),
    // V1: a user belongs to exactly one household.
    uniqueIndex("household_members_user_key").on(t.userId),
  ],
);

export const householdInvites = pgTable(
  "household_invites",
  {
    id: id(),
    householdId: uuid("household_id")
      .notNull()
      .references(() => households.id, { onDelete: "cascade" }),
    code: text("code").notNull(),
    expiresAt: tz("expires_at").notNull(),
    createdBy: uuid("created_by").references(() => users.id, { onDelete: "set null" }),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [uniqueIndex("household_invites_code_key").on(t.code), check("household_invites_code_format", sql`${t.code} ~ '^[A-HJ-NP-Z2-9]{8}$'`)],
);

export const shoppingLists = pgTable(
  "shopping_lists",
  {
    id: id(),
    householdId: uuid("household_id")
      .notNull()
      .references(() => households.id, { onDelete: "cascade" }),
    name: text("name").notNull(),
    isDefault: boolean("is_default").notNull().default(false),
    position: integer("position").notNull().default(0),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [
    index("shopping_lists_household_idx").on(t.householdId),
    // Exactly one default list per household (at most one via index; at least one via service logic).
    uniqueIndex("shopping_lists_one_default").on(t.householdId).where(sql`${t.isDefault}`),
  ],
);

// ---------------------------------------------------------------------------
// Products
// ---------------------------------------------------------------------------

export const products = pgTable(
  "products",
  {
    ean: text("ean").primaryKey(),
    name: text("name"),
    brand: text("brand"),
    quantityLabel: text("quantity_label"),
    imageUrl: text("image_url"),
    offCategories: text("off_categories").array().notNull().default(sql`'{}'::text[]`),
    category: categoryEnum("category").notNull().default("sonstiges"),
    source: productSourceEnum("source").notNull(),
    /** Null while the Open Food Facts lookup has not succeeded yet. */
    fetchedAt: tz("fetched_at"),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [check("products_ean_format", sql`${t.ean} ~ '^([0-9]{8}|[0-9]{13})$'`)],
);

export const productOverrides = pgTable(
  "product_overrides",
  {
    householdId: uuid("household_id")
      .notNull()
      .references(() => households.id, { onDelete: "cascade" }),
    ean: text("ean").notNull(),
    name: text("name").notNull(),
    category: categoryEnum("category"),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [primaryKey({ columns: [t.householdId, t.ean] })],
);

/** Background retries of failed Open Food Facts lookups (1 min, 10 min, 1 h). */
export const productRefreshJobs = pgTable("product_refresh_jobs", {
  ean: text("ean").primaryKey(),
  attempts: integer("attempts").notNull().default(0),
  nextAttemptAt: tz("next_attempt_at").notNull(),
  createdAt: createdAt(),
  updatedAt: updatedAt(),
});

// ---------------------------------------------------------------------------
// Items
// ---------------------------------------------------------------------------

export const listItems = pgTable(
  "list_items",
  {
    id: id(),
    listId: uuid("list_id")
      .notNull()
      .references(() => shoppingLists.id, { onDelete: "cascade" }),
    ean: text("ean"),
    name: text("name").notNull(),
    quantity: integer("quantity").notNull().default(1),
    category: categoryEnum("category").notNull().default("sonstiges"),
    status: itemStatusEnum("status").notNull().default("open"),
    checkedAt: tz("checked_at"),
    addedByUserId: uuid("added_by_user_id").references(() => users.id, { onDelete: "set null" }),
    version: integer("version").notNull().default(1),
    /** Unknown product or in-store item that still needs a name. */
    needsName: boolean("needs_name").notNull().default(false),
    /** Writing transaction, maintained by trigger; delta-sync cursor. */
    changeXid: xid8("change_xid").notNull().default(sql`pg_current_xact_id()`),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [
    check("list_items_quantity_positive", sql`${t.quantity} >= 1`),
    uniqueIndex("list_items_one_open_per_ean").on(t.listId, t.ean).where(sql`${t.status} = 'open' AND ${t.ean} IS NOT NULL`),
    index("list_items_list_idx").on(t.listId),
    index("list_items_list_change_idx").on(t.listId, t.changeXid),
  ],
);

/** IDs of deleted items for delta sync; filled by trigger, pruned after 30 days. */
export const deletedListItems = pgTable(
  "deleted_list_items",
  {
    id: uuid("id").primaryKey(),
    listId: uuid("list_id").notNull(),
    changeXid: xid8("change_xid").notNull().default(sql`pg_current_xact_id()`),
    deletedAt: tz("deleted_at").notNull().defaultNow(),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [index("deleted_list_items_list_change_idx").on(t.listId, t.changeXid)],
);

// ---------------------------------------------------------------------------
// Scans
// ---------------------------------------------------------------------------

export const scanEvents = pgTable(
  "scan_events",
  {
    id: id(),
    userId: uuid("user_id")
      .notNull()
      .references(() => users.id, { onDelete: "cascade" }),
    householdId: uuid("household_id")
      .notNull()
      .references(() => households.id, { onDelete: "cascade" }),
    listId: uuid("list_id").references(() => shoppingLists.id, { onDelete: "set null" }),
    ean: text("ean").notNull(),
    mode: scanModeEnum("mode").notNull(),
    quantity: integer("quantity").notNull(),
    clientEventId: uuid("client_event_id").notNull(),
    scannedAt: tz("scanned_at").notNull(),
    result: jsonb("result").notNull(),
    undoneAt: tz("undone_at"),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [
    uniqueIndex("scan_events_client_event_id_key").on(t.clientEventId),
    index("scan_events_household_created_idx").on(t.householdId, t.createdAt),
    index("scan_events_created_idx").on(t.createdAt),
  ],
);

// ---------------------------------------------------------------------------
// Push
// ---------------------------------------------------------------------------

export const pushTokens = pgTable(
  "push_tokens",
  {
    id: id(),
    userId: uuid("user_id")
      .notNull()
      .references(() => users.id, { onDelete: "cascade" }),
    sessionId: uuid("session_id")
      .notNull()
      .references(() => sessions.id, { onDelete: "cascade" }),
    platform: pushPlatformEnum("platform").notNull(),
    token: text("token").notNull(),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [uniqueIndex("push_tokens_token_key").on(t.token), index("push_tokens_user_idx").on(t.userId)],
);

/** New items waiting to be sent as one bundled push per user (SPEC §5.5). */
export const pendingPushItems = pgTable(
  "pending_push_items",
  {
    id: id(),
    userId: uuid("user_id")
      .notNull()
      .references(() => users.id, { onDelete: "cascade" }),
    itemName: text("item_name").notNull(),
    createdAt: createdAt(),
    updatedAt: updatedAt(),
  },
  (t) => [index("pending_push_items_user_idx").on(t.userId)],
);

/** Last push sent per user, for the 5-minute bundling window. */
export const pushDispatchState = pgTable("push_dispatch_state", {
  userId: uuid("user_id")
    .primaryKey()
    .references(() => users.id, { onDelete: "cascade" }),
  lastSentAt: tz("last_sent_at").notNull(),
  createdAt: createdAt(),
  updatedAt: updatedAt(),
});

export type ListItemRow = typeof listItems.$inferSelect;
export type ProductRow = typeof products.$inferSelect;
export type ScanEventRow = typeof scanEvents.$inferSelect;
export type ShoppingListRow = typeof shoppingLists.$inferSelect;
export type Category = (typeof categoryEnum.enumValues)[number];
