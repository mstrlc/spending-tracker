import { useState } from "react";
import { PlusIcon } from "lucide-react";
import { Link, useNavigate } from "react-router";
import { useAccounts, useDeleteGoal, useGoals, useMembers, useSaveGoal } from "../api/hooks";
import type { Goal, GoalAccount } from "../api/types";
import { AccountLabel, Chip, PersonLabel } from "../chips";
import { useHousehold } from "../households/HouseholdPages";
import { formatDate, formatMonth, todayIso } from "../lib/dates";
import { formatAmount } from "../lib/money";
import { EmptyState, ErrorText, Money, PageHeader, PageIntro, RowMenu, Sheet, SkeletonRows, Summary, Surface } from "../ui";
import { usePendingDeleteIds, useUndoableDelete, useUndoableSave } from "../undo";
import { goalToInput, HEALTH, percentSaved } from "./goal";
import { GoalBar } from "./GoalBar";
import { GoalForm, MoneyForm } from "./GoalForm";
import { Button } from "@/components/ui/button";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { cn } from "@/lib/utils";

type Editor = { mode: "closed" } | { mode: "add" } | { mode: "edit"; goal: Goal } | { mode: "money"; goal: Goal };

export function GoalsPage() {
  const household = useHousehold();
  const { currency } = household;
  const goals = useGoals(household.id, todayIso());
  const members = useMembers(household.id).data ?? [];
  const saveGoal = useSaveGoal(household.id);
  const deleteGoal = useDeleteGoal(household.id);
  const save = useUndoableSave("Goal", saveGoal, deleteGoal);
  const remove = useUndoableDelete("Goal", deleteGoal);
  const pendingDeletes = usePendingDeleteIds();
  const [editor, setEditor] = useState<Editor>({ mode: "closed" });
  const close = () => setEditor({ mode: "closed" });
  const navigate = useNavigate();
  const pageOf = (g: Goal) => `/h/${household.id}/goals/${g.id}`;

  const overview = goals.data;
  const shown = (overview?.goals ?? []).filter((g) => !pendingDeletes.has(g.id));
  const active = shown.filter((g) => g.status === "active");
  const done = shown.filter((g) => g.status === "done");

  const setStatus = (g: Goal, status: Goal["status"]) =>
    save.mutate({ id: g.id, input: goalToInput(g, { status }), previous: goalToInput(g) });
  const forget = (g: Goal) => remove.schedule({ id: g.id, version: g.version });
  const amount = (minor: number) => <Money currency={currency}>{formatAmount(minor, currency)}</Money>;

  return (
    <>
      <PageHeader title="Goals">
        <Button onClick={() => setEditor({ mode: "add" })} disabled={!overview}>
          <PlusIcon /> Add
        </Button>
      </PageHeader>
      <PageIntro>
        What your savings are for. Assign parts of your balances to goals; the money stays in its accounts, and what's left unassigned is
        yours to spend or plan.
      </PageIntro>

      {overview && active.length > 0 && (
        <Summary
          items={[
            { label: "Not assigned", value: overview.unassignedMinor === null ? "Unknown" : amount(overview.unassignedMinor) },
            { label: "Assigned to goals", value: amount(overview.assignedMinor) },
            overview.liquidMinor !== null && { label: "Money at hand", value: amount(overview.liquidMinor) },
            overview.monthlyMinor > 0 && { label: "Planned a month", value: amount(overview.monthlyMinor) },
          ]}
        />
      )}
      {overview && active.length > 0 && overview.unassignedMinor !== null && overview.unassignedMinor < 0 && (
        <p className="max-w-prose text-sm text-destructive" role="status">
          Your goals claim more than you have at hand. Take some money back from one of them.
        </p>
      )}
      {overview && overview.liquidMinor === null && (
        <p className="max-w-prose text-sm text-muted-foreground">
          No account has a balance yet, so the app can't say what's left. Connect a bank, or add a balance to an account.
        </p>
      )}

      <ErrorText error={goals.error} />
      <ErrorText error={save.error} />
      <ErrorText error={remove.error} />

      <Surface>
        {goals.isPending && <SkeletonRows rows={3} />}
        {overview && active.length === 0 && (
          <EmptyState title="No goals yet">Start with a buffer of a few months' spending, then add what you're saving for.</EmptyState>
        )}
        {active.length > 0 && (
          <Table>
            <TableHeader>
              <TableRow className="hover:bg-transparent">
                <TableHead>Goal</TableHead>
                {members.length > 1 && <TableHead className="max-xl:hidden">Whose</TableHead>}
                <TableHead className="max-md:hidden">By</TableHead>
                <TableHead className="text-right max-md:hidden">A month</TableHead>
                <TableHead className="text-right">Saved</TableHead>
                <TableHead className="w-12">
                  <span className="sr-only">Actions</span>
                </TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {active.map((g) => (
                <TableRow key={g.id} className="cursor-pointer" onClick={() => navigate(pageOf(g))}>
                  <TableCell className="min-w-40 whitespace-normal">
                    <div className="flex flex-wrap items-center gap-2 font-medium">
                      <Link to={pageOf(g)} className="underline-offset-4 hover:underline" onClick={(e) => e.stopPropagation()}>
                        {g.name}
                      </Link>
                      <HealthChip goal={g} />
                    </div>
                    <GoalBar goal={g} className="mt-2 max-w-64" />
                  </TableCell>
                  {members.length > 1 && (
                    <TableCell className="max-xl:hidden">
                      <PersonLabel members={members} userId={g.ownerUserId} />
                    </TableCell>
                  )}
                  <TableCell className="whitespace-normal max-md:hidden">
                    <div className={cn("whitespace-nowrap", !g.targetDate && "text-muted-foreground")}>{g.targetDate ? formatDate(g.targetDate) : "No date"}</div>
                    {g.expectedMonth && <div className="text-xs text-muted-foreground">At this pace {formatMonth(g.expectedMonth)}</div>}
                  </TableCell>
                  <TableCell className="text-right max-md:hidden">
                    {g.monthlyMinor > 0 ? <span className="amount">{formatAmount(g.monthlyMinor, currency)}</span> : <span className="text-muted-foreground">No plan</span>}
                    {g.neededMonthlyMinor !== null && g.health !== "on_track" && (
                      <div className="text-xs text-muted-foreground">
                        Needs <span className="amount">{formatAmount(g.neededMonthlyMinor, currency)}</span>
                      </div>
                    )}
                  </TableCell>
                  <TableCell className="text-right">
                    <span className="amount">{formatAmount(g.savedMinor, currency)}</span>
                    <div className="text-xs text-muted-foreground">
                      {g.targetMinor === null ? (
                        `${g.targetMonths} months of spending`
                      ) : (
                        <>
                          {percentSaved(g)}% of <span className="amount">{formatAmount(g.targetMinor, currency)}</span>
                        </>
                      )}
                    </div>
                    {g.paidMinor > 0 && (
                      <div className="text-xs text-muted-foreground">
                        <span className="amount">{formatAmount(g.paidMinor, currency)}</span> paid already
                      </div>
                    )}
                  </TableCell>
                  <TableCell className="text-right" onClick={(e) => e.stopPropagation()}>
                    <RowMenu
                      label={g.name}
                      actions={[
                        { label: "Budget", onSelect: () => navigate(pageOf(g)) },
                        { label: "Assign money…", onSelect: () => setEditor({ mode: "money", goal: g }) },
                        { label: "Edit", onSelect: () => setEditor({ mode: "edit", goal: g }) },
                        { label: "Mark as done", onSelect: () => setStatus(g, "done") },
                        { label: "Delete", destructive: true, onSelect: () => forget(g) },
                      ]}
                    />
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </Surface>

      {overview && active.length > 0 && overview.accounts.length > 0 && <AccountsSection accounts={overview.accounts} assignedMinor={overview.assignedMinor} currency={currency} />}

      {done.length > 0 && (
        <section className="flex flex-col gap-3">
          <h2 className="font-medium">Done</h2>
          <Surface>
            <Table>
              <TableBody>
                {done.map((g) => (
                  <TableRow key={g.id}>
                    <TableCell className="whitespace-normal font-medium">
                      <Link to={pageOf(g)} className="underline-offset-4 hover:underline">
                        {g.name}
                      </Link>
                    </TableCell>
                    <TableCell className="amount text-right text-muted-foreground">{formatAmount(g.savedMinor, currency)}</TableCell>
                    <TableCell className="w-12 text-right">
                      <RowMenu
                        label={g.name}
                        actions={[
                          { label: "Active again", onSelect: () => setStatus(g, "active") },
                          { label: "Delete", destructive: true, onSelect: () => forget(g) },
                        ]}
                      />
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </Surface>
        </section>
      )}

      <Sheet
        open={editor.mode !== "closed"}
        onClose={close}
        title={editor.mode === "edit" ? editor.goal.name : editor.mode === "money" ? `Money for ${editor.goal.name}` : "Add goal"}
      >
        {overview && editor.mode === "add" && <GoalForm overview={overview} onDone={close} />}
        {overview && editor.mode === "edit" && <GoalForm key={editor.goal.id} goal={editor.goal} overview={overview} onDone={close} />}
        {overview && editor.mode === "money" && <MoneyForm key={editor.goal.id} goal={editor.goal} overview={overview} onDone={close} />}
      </Sheet>
    </>
  );
}

export function HealthChip({ goal }: { goal: Pick<Goal, "health"> }) {
  const health = HEALTH[goal.health];
  return health && <Chip tone={health.tone}>{health.label}</Chip>;
}

/** What each account holds and how much of it goals claim, then what they claim from no account in particular. */
function AccountsSection({ accounts, assignedMinor, currency }: { accounts: GoalAccount[]; assignedMinor: number; currency: string }) {
  const anyAccount = assignedMinor - accounts.reduce((sum, a) => sum + a.assignedMinor, 0);
  const household = useHousehold();
  const named = useAccounts(household.id).data ?? [];
  return (
    <section className="flex flex-col gap-3">
      <h2 className="font-medium">Where the money is</h2>
      <Surface>
        <Table>
          <TableHeader>
            <TableRow className="hover:bg-transparent">
              <TableHead>Account</TableHead>
              <TableHead className="text-right max-md:hidden">Holds</TableHead>
              <TableHead className="text-right">Assigned</TableHead>
              <TableHead className="text-right">Free</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {accounts.map((a) => (
              <TableRow key={a.accountId}>
                <TableCell className="whitespace-normal">
                  <AccountLabel account={named.find((n) => n.id === a.accountId)} />
                </TableCell>
                <TableCell className="amount text-right max-md:hidden">
                  {a.valueMinor === null ? <span className="font-sans text-muted-foreground">No balance</span> : formatAmount(a.valueMinor, currency)}
                </TableCell>
                <TableCell className="amount text-right">{formatAmount(a.assignedMinor, currency)}</TableCell>
                <TableCell className={cn("amount text-right", a.freeMinor !== null && a.freeMinor < 0 && "text-destructive")}>
                  {a.freeMinor === null ? "–" : formatAmount(a.freeMinor, currency)}
                </TableCell>
              </TableRow>
            ))}
            {anyAccount > 0 && (
              <TableRow>
                <TableCell className="whitespace-normal text-muted-foreground">Any account</TableCell>
                <TableCell className="max-md:hidden" />
                <TableCell className="amount text-right">{formatAmount(anyAccount, currency)}</TableCell>
                <TableCell />
              </TableRow>
            )}
          </TableBody>
        </Table>
      </Surface>
    </section>
  );
}
