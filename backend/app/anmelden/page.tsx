import { redirect } from "next/navigation";
import { messages } from "@/src/web/i18n";
import { webSession } from "@/src/web/session";
import { SignInForm } from "./sign-in-form";

export const dynamic = "force-dynamic";

export default async function SignInPage() {
  if (await webSession()) redirect("/liste");
  const { t } = await messages();
  return (
    <main>
      <h1>{t.signInTitle}</h1>
      <SignInForm t={{ email: t.email, password: t.password, signIn: t.signIn, wrongCredentials: t.wrongCredentials, tooManyAttempts: t.tooManyAttempts }} />
      <p className="hint">{t.noAccountHint}</p>
      <footer>
        <a href="/datenschutz">{t.privacy}</a>
      </footer>
    </main>
  );
}
