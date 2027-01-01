import { useState } from "react";
import { ArrowLeftIcon, PlusIcon } from "lucide-react";
import { Link, useParams } from "react-router";
import { useDeleteGoalLine, useGoals, useSaveGoalLine } from "../api/hooks";
import type { GoalLine } from "../api/types";
import { Chip } from "../chips";
import { useHousehold } from "../households/HouseholdPages";
import { formatDate, todayIso } from "../lib/dates";
import { formatAmount } from "../lib/money";
import { EmptyState, ErrorText, Money, PageHeader, RowMenu, Sheet, SkeletonRows, Summary, Surface } from "../ui";
import { usePendingDeleteIds, useUndoableDelete, useUndoableSave } from "../undo";
import { lineState, lineToInput, totals } from "./budget";
import { percentSaved } from "./goal";
import { GoalBar } from "./GoalBar";
import { GoalForm, MoneyForm } from "./GoalForm";
import { GoalLineForm, PaymentsPanel } from "./GoalLineForm";
import { HealthChip } from "./GoalsPage";
import { Button } from "@/components/ui/button";
import { Table, TableBody, TableCell, TableFooter, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { cn } from "@/lib/utils";

type Editor = { mode: "closed" | "goal" | "money" | "add" } | { mode: "line" | "payments"; lineId: string };

/** One goal: how far it is, and its budget with what was agreed and paid. */
export function GoalPage() {
  const household = useHousehold();
  const { currency } = household;
  const { goalId = "" } = useParams();
  const today = todayIso();
  const goals = useGoals(household.id, today);
  const saveLine = useSaveGoalLine(household.id, goalId);
  const deleteLine = useDeleteGoalLine(household.id, goalId);
  const save = useUndoableSave("Budget line", saveLine, deleteLine);
  const remove = useUndoableDelete("Budget line", deleteLine);
  const pendingDeletes = usePendingDeleteIds();
  const [editor, setEditor] = useState<Editor>({ mode: "closed" });
  const close = () => setEditor({ mode: "closed" });

  const overview = goals.data;
  const goal = overview?.goals.find((g) => g.id === goalId);
  const amount = (minor: number) => <Money currency={currency}>{formatAmount(minor, currency)}</Money>;
  const back = (
    <Link to={`/h/${household.id}/goals`} className="inline-flex items-center gap-1.5 self-start text-sm text-muted-foreground hover:text-foreground">
      <ArrowLeftIcon className="size-4" /> All goals
    </Link>
  );

  if (!overview || !goal) {
    return (
      <>
        {back}
        <ErrorText error={goals.error} />
        {goals.isPending && <SkeletonRows rows={4} />}
        {overview && <EmptyState title="This goal is gone">It was deleted, or the link is wrong.</EmptyState>}
      </>
    );
  }

  const lines = goal.lines.filter((l) => !pendingDeletes.has(l.id));
  const total = totals(lines);
  const over = goal.targetMinor === null ? 0 : total.expected - goal.targetMinor;
  // Looked up each time, so the panel follows what was just linked.
  const edited = "lineId" in editor ? goal.lines.find((l) => l.id === editor.lineId) : undefined;
  const setSettled = (line: GoalLine, settled: boolean) =>
    save.mutate({ id: line.id, input: lineToInput(line, { settled }), previous: lineToInput(line) });

  return (
    <>
      {back}
      <PageHeader
        title={
          <span className="flex flex-wrap items-center gap-3">
            {goal.name}
            <HealthChip goal={goal} />
          </span>
        }
      >
        <Button variant="outline" onClick={() => setEditor({ mode: "goal" })}>
          Edit
        </Button>
        <Button variant="outline" onClick={() => setEditor({ mode: "money" })}>
          Assign money
        </Button>
      </PageHeader>

      <div className="flex flex-col gap-4">
        <Summary
          items={[
            { label: "Put towards it", value: amount(goal.savedMinor) },
            goal.targetMinor !== null && { label: `Target${goal.targetDate ? ` by ${formatDate(goal.targetDate)}` : ""}`, value: amount(goal.targetMinor) },
            goal.paidMinor > 0 && { label: "Paid already", value: amount(goal.paidMinor) },
            total.expected > total.paid && { label: "Left to pay", value: amount(total.expected - total.paid) },
          ]}
        />
        {goal.targetMinor !== null && (
          <div className="flex max-w-md items-center gap-3">
            <GoalBar goal={goal} className="flex-1" />
            <span className="amount text-sm">{percentSaved(goal)}%</span>
          </div>
        )}
        {goal.notes && <p className="max-w-prose text-sm text-muted-foreground">{goal.notes}</p>}
      </div>
      <ErrorText error={save.error} />
      <ErrorText error={remove.error} />

      <section className="flex flex-col gap-3">
        <div className="flex items-center justify-between gap-3">
          <h2 className="font-medium">Budget</h2>
          <Button size="sm" onClick={() => setEditor({ mode: "add" })}>
            <PlusIcon /> Add line
          </Button>
        </div>
        {lines.length > 0 && over > 0 && (
          <p className="text-sm text-destructive" role="status">
            The budget comes to <span className="amount">{formatAmount(over, currency)}</span> more than the goal's target.
          </p>
        )}
        <Surface>
          {lines.length === 0 ? (
            <EmptyState title="No budget yet">
              Split the goal into what it's made of, each with the most it may cost. Then link the expenses that pay for it.
            </EmptyState>
          ) : (
            <Table>
              <TableHeader>
                <TableRow className="hover:bg-transparent">
                  <TableHead>What</TableHead>
                  <TableHead className="text-right max-md:hidden">At most</TableHead>
                  <TableHead className="text-right">Expected</TableHead>
                  <TableHead className="text-right">Paid</TableHead>
                  <TableHead className="w-12">
                    <span className="sr-only">Actions</span>
                  </TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {lines.map((l) => {
                  const state = lineState(l, today);
                  return (
                    <TableRow key={l.id} className="cursor-pointer" onClick={() => setEditor({ mode: "line", lineId: l.id })}>
                      <TableCell className="whitespace-normal">
                        <div className="flex flex-wrap items-center gap-2 font-medium">
                          {l.name}
                          {state && <Chip tone={state.tone}>{state.label}</Chip>}
                        </div>
                        {(l.dueDate || l.notes) && (
                          <div className="text-xs text-muted-foreground">
                            {[l.dueDate && !l.settled && `Due ${formatDate(l.dueDate)}`, l.notes].filter(Boolean).join(", ")}
                          </div>
                        )}
                      </TableCell>
                      <TableCell className="amount text-right text-muted-foreground max-md:hidden">{formatAmount(l.plannedMinor, currency)}</TableCell>
                      <TableCell className={cn("amount text-right", l.expectedMinor > l.plannedMinor && "text-destructive")}>
                        {formatAmount(l.expectedMinor, currency)}
                      </TableCell>
                      <TableCell className="text-right" onClick={(e) => e.stopPropagation()}>
                        <Button
                          variant="ghost"
                          size="sm"
                          className="-mr-2.5"
                          aria-label={`Payments for ${l.name}`}
                          onClick={() => setEditor({ mode: "payments", lineId: l.id })}
                        >
                          {l.expenses.length > 0 ? <span className="amount">{formatAmount(l.paidMinor, currency)}</span> : "Link"}
                        </Button>
                      </TableCell>
                      <TableCell className="text-right" onClick={(e) => e.stopPropagation()}>
                        <RowMenu
                          label={l.name}
                          actions={[
                            { label: "Payments…", onSelect: () => setEditor({ mode: "payments", lineId: l.id }) },
                            { label: "Edit", onSelect: () => setEditor({ mode: "line", lineId: l.id }) },
                            l.settled
                              ? { label: "Not settled yet", onSelect: () => setSettled(l, false) }
                              : { label: "Nothing more to pay", onSelect: () => setSettled(l, true) },
                            { label: "Delete", destructive: true, onSelect: () => remove.schedule({ id: l.id, version: l.version }) },
                          ]}
                        />
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
              <TableFooter>
                <TableRow className="hover:bg-transparent">
                  <TableCell>Together</TableCell>
                  <TableCell className="amount text-right max-md:hidden">{formatAmount(total.planned, currency)}</TableCell>
                  <TableCell className="amount text-right">{formatAmount(total.expected, currency)}</TableCell>
                  <TableCell className="amount text-right">{formatAmount(total.paid, currency)}</TableCell>
                  <TableCell />
                </TableRow>
              </TableFooter>
            </Table>
          )}
        </Surface>
        {goal.paidMinor > 0 && (
          <p className="max-w-prose text-xs text-muted-foreground">What's paid is drawn from the money assigned to the goal, so there's nothing to take back by hand.</p>
        )}
      </section>

      <Sheet
        open={editor.mode !== "closed" && !("lineId" in editor && !edited)}
        onClose={close}
        title={
          editor.mode === "goal"
            ? goal.name
            : editor.mode === "money"
              ? `Money for ${goal.name}`
              : editor.mode === "payments"
                ? `Payments for ${edited?.name ?? ""}`
                : (edited?.name ?? "Add to the budget")
        }
      >
        {editor.mode === "goal" && <GoalForm goal={goal} overview={overview} onDone={close} />}
        {editor.mode === "money" && <MoneyForm goal={goal} overview={overview} onDone={close} />}
        {editor.mode === "add" && <GoalLineForm goal={goal} onDone={close} />}
        {editor.mode === "line" && edited && <GoalLineForm key={edited.id} goal={goal} line={edited} onDone={close} />}
        {editor.mode === "payments" && edited && <PaymentsPanel key={edited.id} line={edited} goals={overview.goals} onDone={close} />}
      </Sheet>
    </>
  );
}
