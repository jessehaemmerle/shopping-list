import { redirect } from "next/navigation";
import { requireHousehold } from "@/src/auth/session";
import { CATEGORIES } from "@/src/services/categories";
import type { ItemDto } from "@/src/services/dto";
import { getItems } from "@/src/services/items";
import { getLists } from "@/src/services/lists";
import { signOutAction, toggleItemAction } from "@/src/web/actions";
import { messages } from "@/src/web/i18n";
import { webSession } from "@/src/web/session";

export const dynamic = "force-dynamic";

export default async function ListPage({ searchParams }: { searchParams: Promise<{ list?: string }> }) {
  const session = await webSession();
  if (!session) redirect("/anmelden");
  const { t } = await messages();

  if (!session.householdId) {
    return (
      <main>
        <Header title={t.listTitle} signOut={t.signOut} />
        <p className="card">{t.noHousehold}</p>
      </main>
    );
  }
  const ctx = requireHousehold(session);
  const { lists } = await getLists(ctx);
  const wanted = (await searchParams).list;
  const current = lists.find((l) => l.id === wanted) ?? lists.find((l) => l.is_default) ?? lists[0];
  if (!current) redirect("/anmelden");
  const { items } = await getItems(ctx, current.id, undefined);

  const open = items.filter((i) => i.status === "open");
  const done = items.filter((i) => i.status === "checked").sort((a, b) => (b.checked_at ?? "").localeCompare(a.checked_at ?? ""));
  const groups = CATEGORIES.map((c) => ({ category: c, items: open.filter((i) => i.category === c).sort((a, b) => a.name.localeCompare(b.name, "de")) })).filter(
    (g) => g.items.length,
  );

  return (
    <main>
      <Header title={current.name} signOut={t.signOut} />
      {lists.length > 1 && (
        <nav className="lists" aria-label={t.lists}>
          {lists.map((l) => (
            <a key={l.id} href={`/liste?list=${l.id}`} aria-current={l.id === current.id ? "page" : undefined}>
              {l.name} ({l.open_count})
            </a>
          ))}
        </nav>
      )}
      {items.length === 0 && <p className="card">{t.emptyList}</p>}
      {groups.map((g) => (
        <section key={g.category} aria-label={t.categories[g.category]}>
          <h2>{t.categories[g.category]}</h2>
          <ItemList items={g.items} listId={current.id} t={t} />
        </section>
      ))}
      {done.length > 0 && (
        <section aria-label={t.done}>
          <h2>{t.done}</h2>
          <ItemList items={done} listId={current.id} t={t} />
        </section>
      )}
      <p className="hint">{t.webHint}</p>
      <footer>
        <a href="/datenschutz">{t.privacy}</a>
        <span>{t.dataSource}</span>
      </footer>
    </main>
  );
}

function Header({ title, signOut }: { title: string; signOut: string }) {
  return (
    <div className="bar">
      <h1>{title}</h1>
      <form action={signOutAction}>
        <button type="submit" className="quiet">
          {signOut}
        </button>
      </form>
    </div>
  );
}

type T = Awaited<ReturnType<typeof messages>>["t"];

function ItemList({ items, listId, t }: { items: ItemDto[]; listId: string; t: T }) {
  return (
    <ul className="items">
      {items.map((item) => {
        const checked = item.status === "checked";
        return (
          <li key={item.id} className={checked ? "checked" : undefined}>
            <form action={toggleItemAction}>
              <input type="hidden" name="id" value={item.id} />
              <input type="hidden" name="version" value={item.version} />
              <input type="hidden" name="status" value={checked ? "open" : "checked"} />
              <input type="hidden" name="list" value={listId} />
              <button type="submit" className="row" aria-label={`${item.name}, ${item.quantity}: ${checked ? t.uncheck : t.check}`}>
                <span className="box" aria-hidden="true">
                  {checked ? "✓" : ""}
                </span>
                <span className="name">
                  {item.name}
                  {item.needs_name && <span className="hint"> · {t.needsName}</span>}
                </span>
                <span className="qty">{item.quantity > 1 ? `× ${item.quantity}` : ""}</span>
              </button>
            </form>
          </li>
        );
      })}
    </ul>
  );
}
