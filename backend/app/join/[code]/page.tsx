import { notFound } from "next/navigation";
import { normalizeInviteCode } from "@/src/services/households";
import { messages } from "@/src/web/i18n";

export default async function JoinPage({ params }: { params: Promise<{ code: string }> }) {
  const code = normalizeInviteCode((await params).code);
  if (!code) notFound();
  const { t } = await messages();
  return (
    <main>
      <h1>{t.joinTitle}</h1>
      <div className="card">
        <p>{t.joinText}</p>
        <p className="code" aria-label={code.split("").join(" ")}>
          {code.slice(0, 4)}-{code.slice(4)}
        </p>
        <p>
          <a className="button" href={`einkauf://join?code=${code}`}>
            {t.joinOpenApp}
          </a>
        </p>
      </div>
      <footer>
        <a href="/datenschutz">{t.privacy}</a>
      </footer>
    </main>
  );
}
