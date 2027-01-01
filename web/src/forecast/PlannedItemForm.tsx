import { useState, type FormEvent } from "react";
import { useDeletePlannedItem, useGoals, useMembers, useSavePlannedItem } from "../api/hooks";
import type { PlannedItem, PlannedKind } from "../api/types";
import { useHousehold } from "../households/HouseholdPages";
import { todayIso } from "../lib/dates";
import { parseMoney, toInputValue } from "../lib/money";
import { ErrorText, Field, FormError, SheetBody, SubmitButton } from "../ui";
import { useUndoableDelete, useUndoableSave } from "../undo";
import { INTERVALS, itemToInput } from "./forecast";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { NativeSelect, NativeSelectOption } from "@/components/ui/native-select";

const FIELDS = ["name", "amountMinor", "date", "lastDate", "ownerUserId", "goalId", "notes"];

/** Adds money expected to come or go, or edits [item]. */
export function PlannedItemForm({ item, onDone }: { item?: PlannedItem; onDone: () => void }) {
  const household = useHousehold();
  const { currency } = household;
  const members = useMembers(household.id).data ?? [];
  const goals = useGoals(household.id, todayIso()).data?.goals ?? [];
  const saveItem = useSavePlannedItem(household.id);
  const deleteItem = useDeletePlannedItem(household.id);
  const save = useUndoableSave("Planned item", saveItem, deleteItem);
  const remove = useUndoableDelete("Planned item", deleteItem);

  const [kind, setKind] = useState<PlannedKind>(item?.kind ?? "income");
  const [name, setName] = useState(item?.name ?? "");
  const [amount, setAmount] = useState(item ? toInputValue(item.amountMinor, currency) : "");
  const [interval, setInterval] = useState(item ? String(item.intervalMonths ?? "") : "1");
  const [date, setDate] = useState(item?.date ?? todayIso());
  const [lastDate, setLastDate] = useState(item?.lastDate ?? "");
  const [ownerUserId, setOwnerUserId] = useState(item?.ownerUserId ?? "");
  const [goalId, setGoalId] = useState(item?.goalId ?? "");
  const [notes, setNotes] = useState(item?.notes ?? "");
  const [hint, setHint] = useState<string | null>(null);

  function submit(e: FormEvent) {
    e.preventDefault();
    const amountMinor = parseMoney(amount, currency);
    if (amountMinor === null || amountMinor <= 0) return setHint("Enter an amount, like 5000.");
    setHint(null);
    save.mutate(
      {
        id: item?.id,
        input: {
          kind,
          name,
          amountMinor,
          date,
          intervalMonths: interval ? Number(interval) : null,
          lastDate: interval && lastDate ? lastDate : null,
          ownerUserId: ownerUserId || null,
          goalId: kind === "expense" && goalId ? goalId : null,
          notes,
          version: item?.version,
        },
        previous: item ? itemToInput(item) : undefined,
      },
      { onSuccess: onDone },
    );
  }

  function handleDelete() {
    if (!item) return;
    remove.schedule({ id: item.id, version: item.version });
    onDone();
  }

  return (
    <form onSubmit={submit} className="flex flex-1 flex-col" aria-label={item ? "Edit planned item" : "Add planned item"}>
      <SheetBody
        footer={
          <>
            {item && (
              <Button type="button" variant="ghost" className="text-destructive" onClick={handleDelete} disabled={remove.isPending}>
                Delete
              </Button>
            )}
            <span className="flex-1" />
            <Button type="button" variant="outline" onClick={onDone}>
              Cancel
            </Button>
            <SubmitButton disabled={save.isPending}>{item ? "Save" : "Add"}</SubmitButton>
          </>
        }
      >
        <Field label="What" name="kind">
          <NativeSelect className="w-full" value={kind} onChange={(e) => setKind(e.target.value as PlannedKind)}>
            <NativeSelectOption value="income">Money coming in</NativeSelectOption>
            <NativeSelectOption value="expense">Money going out</NativeSelectOption>
          </NativeSelect>
        </Field>
        <Field label="Name" name="name" error={save.error}>
          <Input
            data-autofocus
            required
            maxLength={200}
            value={name}
            placeholder={kind === "income" ? "e.g. Salary" : "e.g. Summer holiday"}
            onChange={(e) => setName(e.target.value)}
          />
        </Field>
        <Field label={`Amount (${currency})`} name="amountMinor" error={save.error} hint={hint}>
          <Input inputMode="decimal" required placeholder="0.00" className="amount h-11 text-lg md:text-lg" value={amount} onChange={(e) => setAmount(e.target.value)} />
        </Field>
        <p className="-mt-2 text-xs text-muted-foreground">
          {kind === "income"
            ? "What arrives on the account, after tax."
            : "Only what your usual spending and recurring payments don't cover; those are counted already."}
        </p>
        <Field label="How often" name="intervalMonths">
          <NativeSelect className="w-full" value={interval} onChange={(e) => setInterval(e.target.value)}>
            <NativeSelectOption value="">Once</NativeSelectOption>
            {INTERVALS.map((i) => (
              <NativeSelectOption key={i.value} value={i.value}>
                {i.label}
              </NativeSelectOption>
            ))}
          </NativeSelect>
        </Field>
        <div className="grid grid-cols-2 gap-3">
          <Field label={interval ? "From" : "On"} name="date" error={save.error}>
            <Input type="date" required value={date} onChange={(e) => setDate(e.target.value)} />
          </Field>
          {interval && (
            <Field label="Until (optional)" name="lastDate" error={save.error}>
              <Input type="date" min={date} value={lastDate} onChange={(e) => setLastDate(e.target.value)} />
            </Field>
          )}
        </div>
        {kind === "expense" && goals.length > 0 && (
          <Field label="Paid from a goal" name="goalId" error={save.error}>
            <NativeSelect className="w-full" value={goalId} onChange={(e) => setGoalId(e.target.value)}>
              <NativeSelectOption value="">No goal</NativeSelectOption>
              {goals
                .filter((g) => g.status === "active" || g.id === goalId)
                .map((g) => (
                  <NativeSelectOption key={g.id} value={g.id}>
                    {g.name}
                  </NativeSelectOption>
                ))}
            </NativeSelect>
          </Field>
        )}
        {kind === "expense" && goals.some((g) => g.id === goalId && g.lines.some((l) => l.dueDate !== null)) && (
          <p className="-mt-2 text-xs text-muted-foreground">This goal's budget lines with a due date are counted already.</p>
        )}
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
        <Field label="Notes" name="notes" error={save.error}>
          <Input value={notes} onChange={(e) => setNotes(e.target.value)} />
        </Field>
        <FormError error={save.error} fields={FIELDS} />
        <ErrorText error={remove.error} />
      </SheetBody>
    </form>
  );
}
