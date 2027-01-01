import { useState, type FormEvent } from "react";
import { PlusIcon, XIcon } from "lucide-react";
import { useAccounts, useDeleteGoal, useMembers, useSaveGoal } from "../api/hooks";
import type { Goal, GoalAccount, GoalPriority, GoalsOverview } from "../api/types";
import { useHousehold } from "../households/HouseholdPages";
import { todayIso } from "../lib/dates";
import { formatAmount, formatMoney, parseMoney, toInputValue } from "../lib/money";
import { ErrorText, Field, FormError, SheetBody, SubmitButton } from "../ui";
import { useUndoableDelete, useUndoableSave } from "../undo";
import { goalToInput, neededMonthly, withMoney } from "./goal";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { NativeSelect, NativeSelectOption } from "@/components/ui/native-select";

const FIELDS = ["name", "targetMinor", "targetMonths", "targetDate", "monthlyMinor", "ownerUserId", "notes"];

type Part = { key: number; accountId: string; amount: string };

/** The accounts money can be assigned from, each with what no goal claims; "" is money at hand in general. */
function AccountOptions({ accounts, currency }: { accounts: GoalAccount[]; currency: string }) {
  const household = useHousehold();
  const named = useAccounts(household.id).data ?? [];
  return (
    <>
      <NativeSelectOption value="">Any account</NativeSelectOption>
      {accounts.map((a) => (
        <NativeSelectOption key={a.accountId} value={a.accountId}>
          {named.find((n) => n.id === a.accountId)?.name ?? "Account"}
          {a.freeMinor !== null && ` (${formatAmount(a.freeMinor, currency)} free)`}
        </NativeSelectOption>
      ))}
    </>
  );
}

/** Adds a goal or edits [goal], the money assigned to it included. */
export function GoalForm({ goal, overview, onDone }: { goal?: Goal; overview: GoalsOverview; onDone: () => void }) {
  const household = useHousehold();
  const { currency } = household;
  const members = useMembers(household.id).data ?? [];
  const saveGoal = useSaveGoal(household.id);
  const deleteGoal = useDeleteGoal(household.id);
  const save = useUndoableSave("Goal", saveGoal, deleteGoal);
  const remove = useUndoableDelete("Goal", deleteGoal);

  const [name, setName] = useState(goal?.name ?? "");
  const [inMonths, setInMonths] = useState(goal?.targetMonths != null);
  const [target, setTarget] = useState(goal?.targetMinor && goal.targetMonths === null ? toInputValue(goal.targetMinor, currency) : "");
  const [months, setMonths] = useState(String(goal?.targetMonths ?? 6));
  const [targetDate, setTargetDate] = useState(goal?.targetDate ?? "");
  const [monthly, setMonthly] = useState(goal?.monthlyMinor ? toInputValue(goal.monthlyMinor, currency) : "");
  const [priority, setPriority] = useState<GoalPriority>(goal?.priority ?? "normal");
  const [ownerUserId, setOwnerUserId] = useState(goal?.ownerUserId ?? "");
  const [notes, setNotes] = useState(goal?.notes ?? "");
  const [parts, setParts] = useState<Part[]>(
    (goal?.allocations ?? []).map((a, key) => ({ key, accountId: a.accountId ?? "", amount: toInputValue(a.amountMinor, currency) })),
  );
  const [hints, setHints] = useState<{ target?: string; monthly?: string; parts?: string }>({});

  const typical = overview.typicalSpendingMinor;
  const targetMinor = inMonths ? (typical === null ? null : typical * Number(months)) : parseMoney(target, currency);
  const savedMinor = parts.reduce((sum, p) => sum + (parseMoney(p.amount, currency) ?? 0), 0);
  const needed = targetMinor ? neededMonthly(targetMinor - savedMinor, targetDate, todayIso()) : null;

  const setPart = (key: number, change: Partial<Part>) => setParts(parts.map((p) => (p.key === key ? { ...p, ...change } : p)));

  function submit(e: FormEvent) {
    e.preventDefault();
    const amount = parseMoney(target, currency);
    const monthlyMinor = monthly.trim() === "" ? 0 : parseMoney(monthly, currency);
    // An emptied or zero amount means nothing is assigned from that account.
    const assigned = parts
      .map((p) => ({ accountId: p.accountId || null, amountMinor: p.amount.trim() === "" ? 0 : parseMoney(p.amount, currency) }))
      .filter((p) => p.amountMinor !== 0);
    const found = {
      target: !inMonths && (amount === null || amount <= 0) ? "Enter how much it takes, like 200000." : undefined,
      monthly: monthlyMinor === null || monthlyMinor < 0 ? "Enter an amount, or leave it empty." : undefined,
      parts: assigned.some((p) => p.amountMinor === null || p.amountMinor < 0)
        ? "Enter amounts like 5000."
        : new Set(assigned.map((p) => p.accountId)).size !== assigned.length
          ? "List each account once."
          : undefined,
    };
    setHints(found);
    if (found.target || found.monthly || found.parts) return;
    save.mutate(
      {
        id: goal?.id,
        input: {
          name,
          targetMinor: inMonths ? null : amount,
          targetMonths: inMonths ? Number(months) : null,
          targetDate: targetDate || null,
          monthlyMinor: monthlyMinor!,
          status: goal?.status ?? "active",
          priority,
          ownerUserId: ownerUserId || null,
          notes,
          allocations: assigned.map((p) => ({ accountId: p.accountId, amountMinor: p.amountMinor! })),
          version: goal?.version,
        },
        previous: goal ? goalToInput(goal) : undefined,
      },
      { onSuccess: onDone },
    );
  }

  function handleDelete() {
    if (!goal) return;
    remove.schedule({ id: goal.id, version: goal.version });
    onDone();
  }

  return (
    <form onSubmit={submit} className="flex flex-1 flex-col" aria-label={goal ? "Edit goal" : "Add goal"}>
      <SheetBody
        footer={
          <>
            {goal && (
              <Button type="button" variant="ghost" className="text-destructive" onClick={handleDelete} disabled={remove.isPending}>
                Delete
              </Button>
            )}
            <span className="flex-1" />
            <Button type="button" variant="outline" onClick={onDone}>
              Cancel
            </Button>
            <SubmitButton disabled={save.isPending}>{goal ? "Save" : "Add"}</SubmitButton>
          </>
        }
      >
        <Field label="Name" name="name" error={save.error}>
          <Input data-autofocus required maxLength={200} value={name} placeholder="e.g. Summer holiday" onChange={(e) => setName(e.target.value)} />
        </Field>
        <div className="grid grid-cols-2 gap-3">
          <Field label="Target" name="targetKind">
            <NativeSelect className="w-full" value={inMonths ? "months" : "amount"} onChange={(e) => setInMonths(e.target.value === "months")}>
              <NativeSelectOption value="amount">An amount</NativeSelectOption>
              <NativeSelectOption value="months">Months of spending</NativeSelectOption>
            </NativeSelect>
          </Field>
          {inMonths ? (
            <Field label="Months" name="targetMonths" error={save.error}>
              <Input type="number" required min={1} max={60} className="amount" value={months} onChange={(e) => setMonths(e.target.value)} />
            </Field>
          ) : (
            <Field label={`Amount (${currency})`} name="targetMinor" error={save.error} hint={hints.target}>
              <Input inputMode="decimal" required placeholder="0.00" className="amount" value={target} onChange={(e) => setTarget(e.target.value)} />
            </Field>
          )}
        </div>
        {inMonths && (
          <p className="-mt-2 text-xs text-muted-foreground">
            {typical === null
              ? "Worked out from your typical month once there's a full month of spending."
              : `Now ${formatMoney(typical * Number(months), currency)}. It follows your typical month's spending, ${formatMoney(typical, currency)}.`}
          </p>
        )}
        <div className="grid grid-cols-2 gap-3">
          <Field label="By (optional)" name="targetDate" error={save.error}>
            <Input type="date" value={targetDate} onChange={(e) => setTargetDate(e.target.value)} />
          </Field>
          <Field label="Put aside a month" name="monthlyMinor" error={save.error} hint={hints.monthly}>
            <Input inputMode="decimal" placeholder="0.00" className="amount" value={monthly} onChange={(e) => setMonthly(e.target.value)} />
          </Field>
        </div>
        {needed !== null && (
          <p className="-mt-2 text-xs text-muted-foreground">Needs {formatMoney(needed, currency)} a month to be there in time.</p>
        )}
        <div className="grid grid-cols-2 gap-3">
          <Field label="Priority" name="priority">
            <NativeSelect className="w-full" value={priority} onChange={(e) => setPriority(e.target.value as GoalPriority)}>
              <NativeSelectOption value="high">High</NativeSelectOption>
              <NativeSelectOption value="normal">Normal</NativeSelectOption>
              <NativeSelectOption value="low">Low</NativeSelectOption>
            </NativeSelect>
          </Field>
          <Field label="Whose" name="ownerUserId" error={save.error}>
            <NativeSelect className="w-full" value={ownerUserId} onChange={(e) => setOwnerUserId(e.target.value)}>
              <NativeSelectOption value="">Joint</NativeSelectOption>
              {members.map((m) => (
                <NativeSelectOption key={m.userId} value={m.userId}>
                  {m.displayName}
                </NativeSelectOption>
              ))}
            </NativeSelect>
          </Field>
        </div>
        <fieldset className="flex flex-col gap-2">
          <legend className="mb-1.5 text-sm font-medium text-muted-foreground">Money assigned to it</legend>
          {parts.map((p, i) => (
            <div key={p.key} className="flex gap-2">
              <NativeSelect aria-label={`Account ${i + 1}`} className="w-full" value={p.accountId} onChange={(e) => setPart(p.key, { accountId: e.target.value })}>
                <AccountOptions accounts={overview.accounts} currency={currency} />
              </NativeSelect>
              <Input
                aria-label={`Assigned from account ${i + 1}`}
                inputMode="decimal"
                placeholder="0.00"
                className="amount w-32 shrink-0 text-right"
                value={p.amount}
                onChange={(e) => setPart(p.key, { amount: e.target.value })}
              />
              <Button type="button" variant="ghost" size="icon" aria-label={`Remove account ${i + 1}`} onClick={() => setParts(parts.filter((o) => o.key !== p.key))}>
                <XIcon />
              </Button>
            </div>
          ))}
          {hints.parts && <p className="text-sm text-destructive" role="alert">{hints.parts}</p>}
          <Button
            type="button"
            variant="outline"
            size="sm"
            className="self-start"
            onClick={() => setParts([...parts, { key: Math.max(-1, ...parts.map((p) => p.key)) + 1, accountId: "", amount: "" }])}
          >
            <PlusIcon /> Assign money
          </Button>
          <p className="text-xs text-muted-foreground">The money stays where it is; this only says what it's for.{(goal?.paidMinor ?? 0) > 0 && ` Count what was paid already (${formatMoney(goal!.paidMinor, currency)}): payments in the budget are drawn from it.`}
          </p>
        </fieldset>
        <Field label="Notes" name="notes" error={save.error}>
          <Input value={notes} onChange={(e) => setNotes(e.target.value)} />
        </Field>
        <FormError error={save.error} fields={FIELDS} />
        <ErrorText error={remove.error} />
      </SheetBody>
    </form>
  );
}

/** Assigns more money to [goal], or takes some back: what a month's saving comes down to. */
export function MoneyForm({ goal, overview, onDone }: { goal: Goal; overview: GoalsOverview; onDone: () => void }) {
  const household = useHousehold();
  const { currency } = household;
  const saveGoal = useSaveGoal(household.id);
  const save = useUndoableSave("Goal", saveGoal, useDeleteGoal(household.id));
  const [direction, setDirection] = useState<"add" | "take">("add");
  const [amount, setAmount] = useState(goal.monthlyMinor && goal.health !== "reached" ? toInputValue(goal.monthlyMinor, currency) : "");
  // Where most of it already is; the server lists the largest first.
  const [accountId, setAccountId] = useState(goal.allocations[0]?.accountId ?? "");
  const [hint, setHint] = useState<string | null>(null);

  function submit(e: FormEvent) {
    e.preventDefault();
    const amountMinor = parseMoney(amount, currency);
    if (amountMinor === null || amountMinor <= 0) return setHint("Enter an amount, like 5000.");
    const allocations = withMoney(goal, accountId || null, direction === "add" ? amountMinor : -amountMinor);
    if (allocations === null) return setHint("That's more than is assigned from this account.");
    setHint(null);
    save.mutate({ id: goal.id, input: goalToInput(goal, { allocations }), previous: goalToInput(goal) }, { onSuccess: onDone });
  }

  return (
    <form onSubmit={submit} className="flex flex-1 flex-col" aria-label={`Money for ${goal.name}`}>
      <SheetBody
        footer={
          <>
            <span className="flex-1" />
            <Button type="button" variant="outline" onClick={onDone}>
              Cancel
            </Button>
            <SubmitButton disabled={save.isPending}>{direction === "add" ? "Assign" : "Take back"}</SubmitButton>
          </>
        }
      >
        <Field label="What to do" name="direction">
          <NativeSelect className="w-full" value={direction} onChange={(e) => setDirection(e.target.value as "add" | "take")}>
            <NativeSelectOption value="add">Assign more to it</NativeSelectOption>
            <NativeSelectOption value="take">Take some back</NativeSelectOption>
          </NativeSelect>
        </Field>
        <Field label={`Amount (${currency})`} name="allocations" error={save.error} hint={hint}>
          <Input data-autofocus inputMode="decimal" required placeholder="0.00" className="amount h-11 text-lg md:text-lg" value={amount} onChange={(e) => setAmount(e.target.value)} />
        </Field>
        <Field label="Account" name="accountId">
          <NativeSelect className="w-full" value={accountId} onChange={(e) => setAccountId(e.target.value)}>
            <AccountOptions accounts={overview.accounts} currency={currency} />
          </NativeSelect>
        </Field>
        <p className="text-xs text-muted-foreground">No money moves: this only says what it's for.</p>
        <FormError error={save.error} fields={["allocations"]} />
      </SheetBody>
    </form>
  );
}
