import { useState } from "react";
import { useCheckOrderMailbox, useOrderMailbox, useReadOrderMailAgain } from "../api/hooks";
import type { OrderMail } from "../api/types";
import { useHousehold } from "../households/HouseholdPages";
import { ErrorText } from "../ui";
import { Chip } from "../chips";
import { Button } from "@/components/ui/button";

const formatTime = (iso: string) => new Date(iso).toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" });

const statusLabel: Record<OrderMail["status"], string> = {
  imported: "Order",
  unrecognised: "Not an order",
  failed: "Couldn't read",
};

/**
 * The household's order mailbox, when the server reads one: which address, when it last looked, and the emails it
 * found. An email that didn't become an order opens to show its text (a forwarding confirmation's code is there).
 */
export function OrderMailboxSection() {
  const household = useHousehold();
  const mailbox = useOrderMailbox(household.id);
  const check = useCheckOrderMailbox(household.id);
  const readAgain = useReadOrderMailAgain(household.id);
  const [open, setOpen] = useState<string | null>(null);
  const data = mailbox.data;
  if (!data) return mailbox.error ? <ErrorText error={mailbox.error} /> : null;
  if (!data.configured && data.mails.length === 0) return null;

  return (
    <section className="flex flex-col gap-2" aria-label="Order mailbox">
      <div className="flex items-start justify-between gap-3">
        <div className="flex min-w-0 flex-col gap-0.5 text-sm">
          <span className="font-medium">Mailbox</span>
          {data.configured ? (
            <span className="text-muted-foreground">
              Reads <span className="text-foreground">{data.address}</span>
              {data.lastCheckedAt ? `, last checked ${formatTime(data.lastCheckedAt)}` : ", not checked yet"}. Forward order
              emails there.
            </span>
          ) : (
            <span className="text-muted-foreground">No longer read for this household.</span>
          )}
        </div>
        {data.configured && (
          <Button type="button" variant="outline" size="sm" disabled={check.isPending} onClick={() => check.mutate()}>
            {check.isPending ? "Checking…" : "Check now"}
          </Button>
        )}
      </div>
      {data.lastError && <p className="text-sm text-destructive">{data.lastError}</p>}
      {check.error && <ErrorText error={check.error} />}
      {check.data && (
        <p className="text-sm text-muted-foreground">
          {check.data.fetched === 0
            ? "Nothing new."
            : `${check.data.fetched} new ${check.data.fetched === 1 ? "email" : "emails"}, ${check.data.imported} ${check.data.imported === 1 ? "order" : "orders"}.`}
        </p>
      )}
      {data.mails.length > 0 && (
        <ul className="flex flex-col divide-y text-sm" aria-label="Received emails">
          {data.mails.map((mail) => {
            const expandable = mail.status !== "imported";
            const expanded = open === mail.id;
            return (
              <li key={mail.id} className="flex flex-col gap-1 py-2">
                <button
                  type="button"
                  className="flex items-baseline justify-between gap-2 text-left disabled:cursor-default"
                  disabled={!expandable}
                  aria-expanded={expandable ? expanded : undefined}
                  onClick={() => setOpen(expanded ? null : mail.id)}
                >
                  <span className="flex min-w-0 flex-col gap-0.5">
                    <span className="truncate font-medium">{mail.orderTitle ?? (mail.subject || "(no subject)")}</span>
                    <span className="truncate text-muted-foreground">
                      {formatTime(mail.receivedAt)}
                      {mail.sender && ` · ${mail.sender}`}
                    </span>
                  </span>
                  <Chip tone={mail.status === "failed" ? "danger" : mail.status === "unrecognised" ? "warning" : "neutral"}>
                    {statusLabel[mail.status]}
                  </Chip>
                </button>
                {mail.error && <span className="text-destructive">{mail.error}</span>}
                {expanded && (
                  <div className="flex flex-col gap-2">
                    {mail.preview.length > 0 && (
                      <pre className="max-h-64 overflow-auto rounded-md bg-muted p-2 font-sans text-xs whitespace-pre-wrap">
                        {mail.preview.join("\n")}
                      </pre>
                    )}
                    {data.configured && (
                      <Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        className="self-start"
                        disabled={readAgain.isPending}
                        onClick={() => readAgain.mutate(mail.id)}
                      >
                        Read again
                      </Button>
                    )}
                  </div>
                )}
              </li>
            );
          })}
        </ul>
      )}
      {readAgain.error && <ErrorText error={readAgain.error} />}
    </section>
  );
}
