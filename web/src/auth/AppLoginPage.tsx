import { useState } from "react";
import { useSearchParams } from "react-router";
import { useApproveAppLogin, useMe } from "../api/hooks";
import { ErrorText } from "../ui";
import { AuthShell } from "./AuthShell";
import { Button } from "@/components/ui/button";

/** The mobile app's own URL scheme. Fixed, so a link can't have the code sent anywhere else. */
const APP_CALLBACK = "dev.spendingtracker.ios://login";

/**
 * Where the mobile app sends you to log in (`/app-login`), so your password manager sees this server's address. It's
 * behind RequireAuth, so you log in first and land back here. The code it returns only works for the app that opened
 * the page (`challenge`); `state` lets the app tell that the answer is to its own question.
 */
export function AppLoginPage() {
  const [params] = useSearchParams();
  const challenge = params.get("challenge");
  const state = params.get("state");
  const me = useMe();
  const approve = useApproveAppLogin();
  const [leaving, setLeaving] = useState(false);

  if (!challenge || !state) {
    return (
      <AuthShell title="Can't log in to the app">
        <p className="text-sm text-muted-foreground">This link is incomplete. Start logging in again from the app.</p>
      </AuthShell>
    );
  }

  function returnToApp(answer: Record<string, string>) {
    setLeaving(true);
    window.location.assign(`${APP_CALLBACK}?${new URLSearchParams({ ...answer, state: state! })}`);
  }

  if (leaving) {
    return (
      <AuthShell title="Returning to the app…">
        <p className="text-sm text-muted-foreground">You can close this page if the app doesn&apos;t open.</p>
      </AuthShell>
    );
  }

  return (
    <AuthShell title="Log in to the Spending Tracker app?">
      <div className="flex flex-col gap-3 text-sm">
        <p>
          The app on this device gets full access as <span className="font-medium">{me.data?.email}</span>: it can see and
          change everything you can.
        </p>
        <p className="text-muted-foreground">Only continue if you just started logging in from the app.</p>
      </div>
      <ErrorText error={approve.error} />
      <div className="flex flex-col gap-2">
        <Button
          size="lg"
          disabled={approve.isPending}
          onClick={() => approve.mutate(challenge, { onSuccess: ({ code }) => returnToApp({ code }) })}
        >
          Log in to the app
        </Button>
        <Button size="lg" variant="outline" disabled={approve.isPending} onClick={() => returnToApp({ error: "access_denied" })}>
          Cancel
        </Button>
      </div>
    </AuthShell>
  );
}
