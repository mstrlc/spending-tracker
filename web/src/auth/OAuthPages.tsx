import { useMemo, useState } from "react";
import { useSearchParams } from "react-router";
import { PlugIcon } from "lucide-react";
import { useConnectedApps, useDisconnectApp, useMe, useOAuthConsent, useOAuthDecision } from "../api/hooks";
import type { OAuthAuthorizeRequest } from "../api/types";
import { useConfirm } from "../dialogs";
import { relativeTime } from "../inbox/syncStatus";
import { EmptyState, ErrorText, Loading } from "../ui";
import { AuthShell } from "./AuthShell";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Label } from "@/components/ui/label";

/** The query an OAuth client sent the browser here with, or null when a required parameter is missing. */
export function authorizeRequestFrom(params: URLSearchParams): OAuthAuthorizeRequest | null {
  const clientId = params.get("client_id");
  const redirectUri = params.get("redirect_uri");
  const responseType = params.get("response_type");
  const codeChallenge = params.get("code_challenge");
  const codeChallengeMethod = params.get("code_challenge_method");
  if (!clientId || !redirectUri || !responseType || !codeChallenge || !codeChallengeMethod) return null;
  return {
    clientId,
    redirectUri,
    responseType,
    codeChallenge,
    codeChallengeMethod,
    state: params.get("state"),
    scope: params.get("scope"),
    resource: params.get("resource"),
  };
}

/**
 * The consent screen (`/oauth/authorize`): an app such as Claude Code asks to read, and maybe to sync banks. It's behind
 * RequireAuth, so you log in first and land back here. The server checks the request; a bad one is shown here,
 * never sent back to the app.
 */
export function OAuthAuthorizePage() {
  const [params] = useSearchParams();
  const request = useMemo(() => authorizeRequestFrom(params), [params]);
  const me = useMe();
  const consent = useOAuthConsent(request);
  const decide = useOAuthDecision();
  const [leaving, setLeaving] = useState(false);
  const [allowSync, setAllowSync] = useState(false);

  function answer(approve: boolean) {
    if (!request) return;
    decide.mutate(
      { request, approve, allowSync: approve && allowSync },
      {
        onSuccess: ({ redirectUrl }) => {
          setLeaving(true);
          window.location.assign(redirectUrl);
        },
      },
    );
  }

  if (!request) {
    return (
      <AuthShell title="Can't connect this app">
        <p className="text-sm text-muted-foreground">
          The link is missing parts an app should have sent. Start connecting again from the app.
        </p>
      </AuthShell>
    );
  }
  if (consent.isPending) return <Loading />;
  if (consent.isError) {
    return (
      <AuthShell title="Can't connect this app">
        <ErrorText error={consent.error} />
      </AuthShell>
    );
  }
  if (leaving) {
    return (
      <AuthShell title="Returning to the app…">
        <p className="text-sm text-muted-foreground">You can close this tab once the app says it's connected.</p>
      </AuthShell>
    );
  }

  const { clientName, redirectTo, approvedBefore, asksToSync } = consent.data;
  return (
    <AuthShell
      title={`Connect ${clientName}?`}
      description={approvedBefore ? "You've connected this app before." : "An app on this computer asks to read your data."}
    >
      <div className="flex flex-col gap-3 text-sm">
        <p>
          <span className="font-medium">{clientName}</span> wants <span className="font-medium">read-only</span>{" "}
          access to every household you belong to: expenses, income, accounts and balances, assets, bank rows,
          orders and the activity log. It can't change anything{asksToSync && " unless you allow the sync below"}.
        </p>
        {asksToSync && (
          <div className="flex items-start gap-2">
            <Checkbox
              id="allow-sync"
              className="mt-0.5"
              checked={allowSync}
              disabled={decide.isPending}
              onCheckedChange={(c) => setAllowSync(c === true)}
            />
            <Label htmlFor="allow-sync" className="flex-col items-start gap-0.5 font-normal">
              Also let it sync bank feeds
              <span className="text-xs text-muted-foreground">
                It can fetch a feed&apos;s new rows from the bank, up to the daily limit. Your automatic rules file rows
                as in any sync. It still can&apos;t edit or delete anything.
              </span>
            </Label>
          </div>
        )}
        <p className="text-muted-foreground">
          It sends you back to <span className="font-mono">{redirectTo}</span>. Only allow this if you just started
          connecting an app yourself. You can disconnect it any time under Connected apps.
        </p>
        {me.data && <p className="text-muted-foreground">Signed in as {me.data.email}.</p>}
      </div>
      <ErrorText error={decide.error} />
      <div className="flex flex-col gap-2">
        <Button disabled={decide.isPending} onClick={() => answer(true)}>
          {allowSync ? "Allow reading and bank syncs" : "Allow read-only access"}
        </Button>
        <Button variant="outline" disabled={decide.isPending} onClick={() => answer(false)}>
          Deny
        </Button>
      </div>
    </AuthShell>
  );
}

/** Account → Connected apps: the apps you approved, with a way to cut each off. */
export function ConnectedAppsDialog({ open, onOpenChange }: { open: boolean; onOpenChange: (open: boolean) => void }) {
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>Connected apps</DialogTitle>
          <DialogDescription>Apps you let read your data, such as Claude Code through the MCP server.</DialogDescription>
        </DialogHeader>
        <ConnectedAppsList />
      </DialogContent>
    </Dialog>
  );
}

// Mounted only while the dialog is open, so the sidebar doesn't load the list (or need the confirm dialog) until then.
function ConnectedAppsList() {
  const apps = useConnectedApps();
  const disconnect = useDisconnectApp();
  const confirm = useConfirm();

  async function remove(id: string, name: string) {
    const ok = await confirm({
      title: `Disconnect ${name}?`,
      description: "It loses access at once. To use it again, connect it again from the app.",
      action: "Disconnect",
    });
    if (ok) disconnect.mutate(id);
  }

  if (apps.isPending) return <Loading />;
  if (apps.isError) return <ErrorText error={apps.error} />;
  if (apps.data.length === 0) {
    return (
      <EmptyState title="No connected apps">
        Connect an MCP client to <span className="font-mono">/api/mcp</span> on this server and approve it here.
      </EmptyState>
    );
  }
  return (
    <>
      <ul className="flex flex-col divide-y">
        {apps.data.map((app) => (
          <li key={app.id} className="flex items-center gap-3 py-2">
            <PlugIcon className="size-4 text-muted-foreground" />
            <span className="grid min-w-0 flex-1 text-sm leading-tight">
              <span className="truncate font-medium">{app.clientName}</span>
              <span className="text-xs text-muted-foreground">
                {app.canSync ? "Reads and syncs banks" : "Read-only"} · connected {relativeTime(app.createdAt)}
                {app.lastUsedAt && ` · last signed in ${relativeTime(app.lastUsedAt)}`}
              </span>
            </span>
            <Button variant="outline" size="sm" disabled={disconnect.isPending} onClick={() => remove(app.id, app.clientName)}>
              Disconnect
            </Button>
          </li>
        ))}
      </ul>
      <ErrorText error={disconnect.error} />
    </>
  );
}
