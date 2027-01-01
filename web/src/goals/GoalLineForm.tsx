import { useState, type FormEvent, type ReactNode } from "react";
import { useDeleteGoalLine, useExpenses, useSaveGoalLine, useSetGoalExpense } from "../api/hooks";
import type { Goal, GoalLine } from "../api/types";
import { useHousehold } from "../households/HouseholdPages";
import { formatDate, shiftDays, todayIso } from "../lib/dates";
import { formatAmount, parseMoney, toInputValue } from "../lib/money";
import { ErrorText, Field, FormError, SheetBody, SkeletonRows, SubmitButton } from "../ui";
import { useUndoableDelete, useUndoableSave } from "../undo";
import { linkable, lineToInput } from "./budget";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";

const FIELDS = ["name", "plannedMinor", "agreedMinor", "dueDate", "notes"];
/** How far back a payment is looked for. */
const PAYMENT_DAYS = 365;
const MAX_SHOWN = 20;

/** Adds a line to the budget of [goal], or edits [line]. */
export function GoalLineForm({ goal, line, onDone }: { goal: Goal; line?: GoalLine; onDone: () => void }) {
  const household = useHousehold();
  const { currency } = household;
  const saveLine = useSaveGoalLine(household.id, goal.id);
  const deleteLine = useDeleteGoalLine(household.id, goal.id);
  const save = useUndoableSave("Budget line", saveLine, deleteLine);
  const remove = useUndoableDelete("Budget line", deleteLine);

  const [name, setName] = useState(line?.name ?? "");
  const [planned, setPlanned] = useState(line ? toInputValue(line.plannedMinor, currency) : "");
  const [agreed, setAgreed] = useState(line && line.agreedMinor !== null ? toInputValue(line.agreedMinor, currency) : "");
  const [dueDate, setDueDate] = useState(line?.dueDate ?? "");
  const [notes, setNotes] = useState(line?.notes ?? "");
  const [hints, setHints] = useState<{ planned?: string; agreed?: string }>({});

  function submit(e: FormEvent) {
    e.preventDefault();
    const plannedMinor = parseMoney(planned, currency);
    const agreedMinor = agreed.trim() === "" ? null : parseMoney(agreed, currency);
    const found = {
      planned: plannedMinor === null || plannedMinor < 0 ? "Enter an amount, like 30000." : undefined,
      agreed: agreed.trim() !== "" && (agreedMinor === null || agreedMinor < 0) ? "Enter an amount, or leave it empty." : undefined,
    };
    setHints(found);
    if (found.planned || found.agreed) return;
    save.mutate(
      {
        id: line?.id,
        input: {
          name,
          plannedMinor: plannedMinor!,
          agreedMinor,
          dueDate: dueDate || null,
          settled: line?.settled ?? false,
          notes,
          version: line?.version,
        },
        previous: line ? lineToInput(line) : undefined,
      },
      { onSuccess: onDone },
    );
  }

  function handleDelete() {
    if (!line) return;
    remove.schedule({ id: line.id, version: line.version });
    onDone();
  }

  return (
    <form onSubmit={submit} className="flex flex-1 flex-col" aria-label={line ? "Edit budget line" : "Add budget line"}>
      <SheetBody
        footer={
          <>
            {line && (
              <Button type="button" variant="ghost" className="text-destructive" onClick={handleDelete} disabled={remove.isPending}>
                Delete
              </Button>
            )}
            <span className="flex-1" />
            <Button type="button" variant="outline" onClick={onDone}>
              Cancel
            </Button>
            <SubmitButton disabled={save.isPending}>{line ? "Save" : "Add"}</SubmitButton>
          </>
        }
      >
        <Field label="Name" name="name" error={save.error}>
          <Input data-autofocus required maxLength={200} value={name} placeholder="e.g. Photographer" onChange={(e) => setName(e.target.value)} />
        </Field>
        <div className="grid grid-cols-2 gap-3">
          <Field label={`At most (${currency})`} name="plannedMinor" error={save.error} hint={hints.planned}>
            <Input inputMode="decimal" required placeholder="0.00" className="amount" value={planned} onChange={(e) => setPlanned(e.target.value)} />
          </Field>
          <Field label="Agreed price (optional)" name="agreedMinor" error={save.error} hint={hints.agreed}>
            <Input inputMode="decimal" placeholder="0.00" className="amount" value={agreed} onChange={(e) => setAgreed(e.target.value)} />
          </Field>
        </div>
        <Field label="Due (optional)" name="dueDate" error={save.error}>
          <Input type="date" value={dueDate} onChange={(e) => setDueDate(e.target.value)} />
        </Field>
        <p className="-mt-2 text-xs text-muted-foreground">With a date, what's left to pay shows up in the forecast.</p>
        <Field label="Notes" name="notes" error={save.error}>
          <Input value={notes} onChange={(e) => setNotes(e.target.value)} />
        </Field>
        <FormError error={save.error} fields={FIELDS} />
        <ErrorText error={remove.error} />
      </SheetBody>
    </form>
  );
}

/** The expenses that paid for [line], and the last year's others to add to them. */
export function PaymentsPanel({ line, goals, onDone }: { line: GoalLine; goals: Goal[]; onDone: () => void }) {
  const household = useHousehold();
  const { currency } = household;
  const today = todayIso();
  const expenses = useExpenses(household.id, shiftDays(today, -PAYMENT_DAYS), today);
  const link = useSetGoalExpense(household.id);
  const [search, setSearch] = useState("");
  const found = linkable(expenses.data ?? [], goals, search);

  return (
    <div className="flex flex-1 flex-col">
      <SheetBody
        footer={
          <>
            <span className="flex-1" />
            <Button type="button" onClick={onDone}>
              Done
            </Button>
          </>
        }
      >
        <section className="flex flex-col gap-2">
          <h3 className="text-sm font-medium text-muted-foreground">Paid for it</h3>
          {line.expenses.length === 0 && <p className="text-sm">Nothing yet. Pick an expense below.</p>}
          <ul className="flex flex-col divide-y">
            {line.expenses.map((e) => (
              <PaymentRow key={e.expenseId} merchant={e.merchant} detail={formatDate(e.date)} amount={formatAmount(e.amountMinor, currency)}>
                <Button
                  type="button"
                  variant="ghost"
                  size="sm"
                  disabled={link.isPending}
                  aria-label={`Remove ${e.merchant || "expense"}`}
                  onClick={() => link.mutate({ expenseId: e.expenseId, lineId: null })}
                >
                  Remove
                </Button>
              </PaymentRow>
            ))}
          </ul>
        </section>
        <section className="flex flex-col gap-2">
          <h3 className="text-sm font-medium text-muted-foreground">Expenses from the last year</h3>
          <Input type="search" aria-label="Search expenses" placeholder="Merchant or note" value={search} onChange={(e) => setSearch(e.target.value)} />
          {expenses.isPending && <SkeletonRows rows={3} />}
          {expenses.data && found.length === 0 && <p className="text-sm text-muted-foreground">No expense matches.</p>}
          <ul className="flex flex-col divide-y">
            {found.slice(0, MAX_SHOWN).map((e) => (
              <PaymentRow
                key={e.id}
                merchant={e.merchant}
                detail={[formatDate(e.date), e.notes].filter(Boolean).join(", ")}
                amount={formatAmount(e.amountMinor - e.refundedMinor, currency)}
              >
                <Button
                  type="button"
                  variant="outline"
                  size="sm"
                  disabled={link.isPending}
                  aria-label={`Add ${e.merchant || "expense"}`}
                  onClick={() => link.mutate({ expenseId: e.id, lineId: line.id })}
                >
                  Add
                </Button>
              </PaymentRow>
            ))}
          </ul>
          {found.length > MAX_SHOWN && (
            <p className="text-xs text-muted-foreground">The newest {MAX_SHOWN} of {found.length}. Search to narrow them down.</p>
          )}
        </section>
        <ErrorText error={expenses.error} />
        <ErrorText error={link.error} />
      </SheetBody>
    </div>
  );
}

function PaymentRow({ merchant, detail, amount, children }: { merchant: string; detail: string; amount: string; children: ReactNode }) {
  return (
    <li className="flex items-center gap-3 py-2 text-sm">
      <div className="min-w-0 flex-1">
        <div className="truncate font-medium">{merchant || "No merchant"}</div>
        <div className="truncate text-xs text-muted-foreground">{detail}</div>
      </div>
      <span className="amount">{amount}</span>
      {children}
    </li>
  );
}
