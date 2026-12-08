/**
 * Bundled "new items" notification (SPEC §5.5). Texts are localized on the
 * device through localization keys; German fallbacks are sent as well.
 */
export type PushMessage = {
  count: number;
  names: string;
  locKey: "push_new_item" | "push_new_items";
  locArgs: string[];
  title: string;
  body: string;
};

export const PUSH_TITLE_LOC_KEY = "push_title";
const MAX_NAMES = 3;

export function buildPushMessage(itemNames: string[]): PushMessage {
  const unique = [...new Set(itemNames.map((n) => n.trim()).filter(Boolean))];
  const count = itemNames.length;
  const shown = unique.slice(0, MAX_NAMES);
  const names = shown.join(", ") + (unique.length > MAX_NAMES ? ", …" : "");
  if (count === 1) {
    return { count, names, locKey: "push_new_item", locArgs: [names], title: "Einkaufsliste", body: `Neu auf der Liste: ${names}` };
  }
  return {
    count,
    names,
    locKey: "push_new_items",
    locArgs: [String(count), names],
    title: "Einkaufsliste",
    body: `${count} neue Artikel: ${names}`,
  };
}
