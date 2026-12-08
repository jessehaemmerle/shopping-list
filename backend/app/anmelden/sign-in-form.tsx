"use client";

import { useActionState } from "react";
import { signInAction, type SignInState } from "@/src/web/actions";

type Texts = { email: string; password: string; signIn: string; wrongCredentials: string; tooManyAttempts: string };

export function SignInForm({ t }: { t: Texts }) {
  const [state, action, pending] = useActionState<SignInState, FormData>(signInAction, { error: null });
  return (
    <form action={action} className="card">
      <label htmlFor="email">{t.email}</label>
      <input id="email" name="email" type="email" autoComplete="username" required maxLength={254} defaultValue={state.email} key={state.email} />
      <label htmlFor="password">{t.password}</label>
      <input id="password" name="password" type="password" autoComplete="current-password" required maxLength={128} autoFocus={Boolean(state.error)} />
      <p>
        <button type="submit" disabled={pending}>
          {t.signIn}
        </button>
      </p>
      {state.error && (
        <p className="error" role="alert">
          {state.error === "rate_limited" ? t.tooManyAttempts : t.wrongCredentials}
        </p>
      )}
    </form>
  );
}
