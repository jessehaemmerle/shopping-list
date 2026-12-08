import type { Category, ListItemRow, ShoppingListRow } from "../db/schema";

/** API representations (snake_case, see openapi.yaml). */

export type ItemDto = {
  id: string;
  list_id: string;
  ean: string | null;
  name: string;
  quantity: number;
  category: Category;
  status: "open" | "checked";
  checked_at: string | null;
  added_by_user_id: string | null;
  version: number;
  needs_name: boolean;
  created_at: string;
  updated_at: string;
};

export type ProductDto = {
  ean: string;
  name: string;
  brand: string | null;
  quantity_label: string | null;
  image_url: string | null;
  category: Category;
  source: "off" | "none" | "override";
  is_instore: boolean;
  needs_name: boolean;
};

export type ListDto = {
  id: string;
  name: string;
  is_default: boolean;
  position: number;
  open_count: number;
};

const iso = (d: Date | string | null): string | null => (d == null ? null : new Date(d).toISOString());

export function toItemDto(row: ListItemRow): ItemDto {
  return {
    id: row.id,
    list_id: row.listId,
    ean: row.ean,
    name: row.name,
    quantity: row.quantity,
    category: row.category,
    status: row.status,
    checked_at: iso(row.checkedAt),
    added_by_user_id: row.addedByUserId,
    version: row.version,
    needs_name: row.needsName,
    created_at: iso(row.createdAt)!,
    updated_at: iso(row.updatedAt)!,
  };
}

export function toListDto(row: ShoppingListRow, openCount: number): ListDto {
  return {
    id: row.id,
    name: row.name,
    is_default: row.isDefault,
    position: row.position,
    open_count: openCount,
  };
}

export { iso };
