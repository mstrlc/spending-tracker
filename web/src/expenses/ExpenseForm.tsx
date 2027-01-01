import { useEffect, useRef, useState, type FormEvent } from "react";
import { Plus, X } from "lucide-react";
import {
  useAccounts,
  useCategories,
  useDeleteExpense,
  useMembers,
  useMerchantExpenses,
  useMerchants,
  useSaveExpense,
  useTrips,
} from "../api/hooks";
import type { BankRowRef, Expense, ExpenseInput, ExpenseLineInput, Order } from "../api/types";
import { categoryTree, spendingCategories } from "../categories/tree";
import { formatDay, todayIso } from "../lib/dates";
import { formatMoney, parseMoney, toInputValue } from "../lib/money";
import { useHousehold } from "../households/HouseholdPages";
import { useUndoableDelete, useUndoableSave } from "../undo";
import { ErrorText, Field, FormError, SheetBody } from "../ui";
import { Button } from "@/components/ui/button";
import { SubmitButton } from "@/ui";
import { Checkbox } from "@/components/ui/checkbox";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { NativeSelect, NativeSelectOptGroup, NativeSelectOption } from "@/components/ui/native-select";
import { SplitEditor } from "../debts/SplitEditor";
import { useExpenseOrders, useMatchOrder } from "../api/hooks";
import { ItemPicture } from "../inbox/OrderPanels";
import { draftFrom, owesLine, sharesFrom } from "../debts/split";
import { refundLines, refundOriginals } from "./refunds";

const FIELDS = [
  "date",
  "amountMinor",
  "merchant",
  "categoryId",
  "lines",
  "accountId",
  "paidByUserId",
  "tripId",
  "originalAmountMinor",
  "originalCurrency",
  "notes",
  "split",
  "refundOfId",
];

type LineDraft = {
  categoryId: string;
  amount: string;
  notes: string;
  /** "" for joint. */
  paidByUserId: string;
};

/** The "Whose" picker's value while split lines belong to different people. */
const MIXED = "__mixed";

/** What a new expense starts with, such as a bank row's suggestion. */
export type ExpenseDraft = Partial<
  Pick<
    Expense,
    | "date"
    | "amountMinor"
    | "merchant"
    | "categoryId"
    | "accountId"
    | "paidByUserId"
    | "notes"
    | "originalAmountMinor"
    | "originalCurrency"
    | "refundOfId"
  >
> & {
  /** Split lines to start from (two or more), such as a bank row's prepared draft. */
  lines?: ExpenseLineInput[];
};

function expenseToInput(e: Expense): ExpenseInput {
  return {
    date: e.date,
    amountMinor: e.amountMinor,
    merchant: e.merchant,
    categoryId: e.categoryId,
    accountId: e.accountId,
    paidByUserId: e.paidByUserId,
    tripId: e.tripId,
    originalAmountMinor: e.originalAmountMinor,
    originalCurrency: e.originalCurrency,
    notes: e.notes,
    split: e.split,
    createsDebt: e.createsDebt,
    lines: e.lines.map((l) => ({ categoryId: l.categoryId, amountMinor: l.amountMinor, notes: l.notes, paidByUserId: l.paidByUserId })),
    refundOfId: e.refundOfId,
    version: e.version,
    bankRows: [],
  };
}

/**
 * Adds expenses (staying open for the next one) or edits [expense]. Lives in a side sheet;
 * [onSaved] reports each saved row, [onDone] closes the sheet. With [bankRows], it adds the one expense those bank
 * rows become, starting from [draft], and closes once saved; [once] does that without bank rows. A negative amount can be a refund of an earlier expense at
 * the same merchant: picking it fills in its category (or lines) and whose; [onOpenExpense] jumps between a refund and
 * its original.
 */
export function ExpenseForm({
  expense,
  draft,
  bankRows,
  once = bankRows !== undefined,
  defaultDate,
  onSaved,
  onOpenExpense,
  onDone,
}: {
  expense?: Expense;
  draft?: ExpenseDraft;
  bankRows?: BankRowRef[];
  once?: boolean;
  defaultDate?: string;
  onSaved?: (expense: Expense) => void;
  onOpenExpense?: (expense: Expense) => void;
  onDone: () => void;
}) {
  const start: ExpenseDraft = expense ?? draft ?? {};
  const household = useHousehold();
  const categories = useCategories(household.id).data ?? [];
  const accounts = useAccounts(household.id).data ?? [];
  const members = useMembers(household.id).data ?? [];
  const trips = useTrips(household.id).data ?? [];
  const merchants = useMerchants(household.id).data ?? [];
  const saveExpense = useSaveExpense(household.id);
  const deleteExpense = useDeleteExpense(household.id);
  const save = useUndoableSave("Expense", saveExpense, deleteExpense);
  const remove = useUndoableDelete("Expense", deleteExpense);
  const amountRef = useRef<HTMLInputElement>(null);
  // The e-shop orders its payment paid: their items, kept apart from the split.
  const orders = useExpenseOrders(household.id, expense?.id).data ?? [];
  const unlinkOrder = useMatchOrder(household.id);

  const [date, setDate] = useState(start.date ?? defaultDate ?? todayIso());
  const [amount, setAmount] = useState(start.amountMinor != null ? toInputValue(start.amountMinor, household.currency) : "");
  const [merchant, setMerchant] = useState(start.merchant ?? "");
  const [categoryId, setCategoryId] = useState(start.categoryId ?? "");
  const startLines = expense ? expense.lines : (draft?.lines ?? []);
  const [hasLines, setHasLines] = useState(expense ? expense.lines.length > 0 : startLines.length >= 2);
  const [lines, setLines] = useState<LineDraft[]>(() =>
    startLines.length >= (expense ? 1 : 2)
      ? startLines.map((l) => ({
          categoryId: l.categoryId ?? "",
          amount: toInputValue(l.amountMinor, household.currency),
          notes: l.notes ?? "",
          paidByUserId: l.paidByUserId ?? "",
        }))
      : [
          { categoryId: expense?.categoryId ?? "", amount: "", notes: "", paidByUserId: start.paidByUserId ?? "" },
          { categoryId: "", amount: "", notes: "", paidByUserId: start.paidByUserId ?? "" },
        ],
  );
  const [accountId, setAccountId] = useState(start.accountId ?? "");
  const [paidByUserId, setPaidByUserId] = useState(start.paidByUserId ?? "");
  // Whose it is follows the account until someone picks it (a draft's suggestion counts as picked).
  const [ownerPicked, setOwnerPicked] = useState(expense !== undefined || draft?.paidByUserId !== undefined);
  const [createsDebt, setCreatesDebt] = useState(expense?.createsDebt ?? true);
  const [ownSplit, setOwnSplit] = useState(expense?.split != null);
  const [splitDraft, setSplitDraft] = useState(() =>
    draftFrom(expense?.split ?? members.map((m) => ({ userId: m.userId, weight: 1 })), members),
  );
  const [notes, setNotes] = useState(start.notes ?? "");
  const [tripId, setTripId] = useState(expense?.tripId ?? "");
  const [foreign, setForeign] = useState(start.originalCurrency != null);
  const [originalCurrency, setOriginalCurrency] = useState(start.originalCurrency ?? "EUR");
  const [originalAmount, setOriginalAmount] = useState(
    start.originalAmountMinor != null && start.originalCurrency
      ? toInputValue(start.originalAmountMinor, start.originalCurrency)
      : "",
  );
  const [refundOfId, setRefundOfId] = useState(start.refundOfId ?? "");
  const [amountError, setAmountError] = useState<string | null>(null);
  const [lastAdded, setLastAdded] = useState<string | null>(null);

  // Archived categories and closed accounts stay selectable only for rows that already use them.
  const usedCategoryIds = new Set([expense?.categoryId, ...(expense?.lines.map((l) => l.categoryId) ?? [])]);
  const tree = categoryTree(spendingCategories(categories).filter((c) => !c.archived || usedCategoryIds.has(c.id)));
  const accountOptions = accounts.filter((a) => a.status === "active" || a.id === expense?.accountId);
  const knownMerchant = merchants.find((m) => m.name.toLowerCase() === merchant.trim().toLowerCase());
  const merchantHint = merchant.trim() && !knownMerchant && merchants.length > 0 ? "New merchant: it'll be added to your list." : null;
  const totalMinor = parseMoney(amount, household.currency);
  const linesTotalMinor = lines.reduce((sum, l) => sum + (parseMoney(l.amount, household.currency) ?? 0), 0);
  const remainingMinor = totalMinor !== null ? totalMinor - linesTotalMinor : null;

  // A refund's original is picked from the expenses at its merchant; the original itself lists its refunds there too.
  const showRefund = (totalMinor ?? 0) < 0 || refundOfId !== "";
  const hasRefunds = (expense?.refundedMinor ?? 0) > 0;
  const atMerchant = useMerchantExpenses(household.id, showRefund || hasRefunds ? knownMerchant?.id : undefined).data ?? [];
  const originals = refundOriginals(atMerchant.filter((e) => e.id !== expense?.id), refundOfId || null);
  const original = atMerchant.find((e) => e.id === refundOfId);
  const refunds = expense ? atMerchant.filter((e) => e.refundOfId === expense.id) : [];

  /** Fills in what a refund takes from its original: category (or lines), whose, trip, and the account when none is set. */
  function applyOriginal(o: Expense) {
    setPaidByUserId(o.paidByUserId ?? "");
    setOwnerPicked(true);
    setTripId(o.tripId ?? "");
    if (!accountId && o.accountId) setAccountId(o.accountId);
    if (o.lines.length > 0) {
      const refund = totalMinor !== null && totalMinor < 0 ? totalMinor : null;
      const parts = refund !== null ? refundLines(o.lines, refund) : o.lines.map((l) => ({ categoryId: l.categoryId, amountMinor: 0, notes: "" }));
      setHasLines(true);
      setLines(
        parts.map((l, i) => ({
          categoryId: l.categoryId ?? "",
          amount: refund !== null ? toInputValue(l.amountMinor, household.currency) : "",
          notes: "",
          paidByUserId: o.lines[i]?.paidByUserId ?? "",
        })),
      );
    } else {
      setHasLines(false);
      setCategoryId(o.categoryId ?? "");
    }
  }

  function pickOriginal(id: string) {
    setRefundOfId(id);
    const picked = atMerchant.find((e) => e.id === id);
    if (picked) applyOriginal(picked);
  }

  // A bank row's refund arrives with its original chosen: fill in from it once it has loaded, once.
  const applied = useRef(false);
  useEffect(() => {
    if (expense || applied.current || !draft?.refundOfId || !original) return;
    applied.current = true;
    applyOriginal(original);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [original]);

  function updateLine(index: number, patch: Partial<LineDraft>) {
    setLines((prev) => prev.map((l, i) => (i === index ? { ...l, ...patch } : l)));
  }

  function addLine() {
    const nextAmount = remainingMinor !== null && remainingMinor !== 0 ? toInputValue(remainingMinor, household.currency) : "";
    // A new line belongs to whoever the lines so far share, else is joint.
    const owners = new Set(lines.map((l) => l.paidByUserId));
    const owner = owners.size === 1 ? [...owners][0] : "";
    setLines((prev) => [...prev, { categoryId: "", amount: nextAmount, notes: "", paidByUserId: owner }]);
  }

  function removeLine(index: number) {
    setLines((prev) => (prev.length <= 2 ? prev : prev.filter((_, i) => i !== index)));
  }

  // Typing a known merchant on a new expense files it under the merchant's category, unless one was picked.
  function changeMerchant(value: string) {
    setMerchant(value);
    if (expense || categoryId) return;
    const known = merchants.find((m) => m.name.toLowerCase() === value.trim().toLowerCase());
    if (known?.defaultCategoryId && categories.some((c) => c.id === known.defaultCategoryId && !c.archived)) {
      setCategoryId(known.defaultCategoryId);
    }
  }

  /** Sets whose the expense is, and every split line's with it. */
  function changeOwner(value: string) {
    setPaidByUserId(value);
    setLines((prev) => prev.map((l) => ({ ...l, paidByUserId: value })));
  }

  function changeAccount(value: string) {
    setAccountId(value);
    if (ownerPicked) return;
    changeOwner(accounts.find((a) => a.id === value)?.ownerUserId ?? "");
  }

  // Whose it is: the lines' common whose when split (MIXED when they differ), else the picker's.
  const lineOwners = [...new Set(lines.map((l) => l.paidByUserId))];
  const mixed = hasLines && lineOwners.length > 1;
  const owner = mixed ? MIXED : hasLines ? (lineOwners[0] ?? "") : paidByUserId;
  // Who paid: the account's owner, null for a joint account, undefined when there's no account.
  const account = accounts.find((a) => a.id === accountId);
  const payer = account ? (account.ownerUserId ?? null) : undefined;
  const mismatch = payer !== undefined && (mixed ? lineOwners.some((o) => (o || null) !== payer) : payer !== (owner || null));
  const name = (userId: string | null) => members.find((m) => m.userId === userId)?.displayName ?? "Someone";
  const debtLabel = mixed
    ? payer === null
      ? "Each person's lines cost them the others' share of the joint account"
      : `Lines that aren't ${name(payer ?? null)}'s make others owe ${name(payer ?? null)}`
    : !owner
      ? `The others owe ${name(payer ?? null)} their share`
      : payer === null
        ? `${name(owner)} owes the others their share of the joint account`
        : `${name(owner)} owes ${name(payer ?? null)} for it`;

  function submit(e: FormEvent) {
    e.preventDefault();
    const split = ownSplit ? sharesFrom(splitDraft) : null;
    if (ownSplit && !split) {
      setAmountError('Give at least one person a share of this expense, in whole numbers, or untick "Split this one differently".');
      return;
    }
    const amountMinor = parseMoney(amount, household.currency);
    if (amountMinor === null || amountMinor === 0) {
      setAmountError("Enter an amount like 129.90. Use a minus sign for a refund.");
      amountRef.current?.focus();
      return;
    }
    const parsedLines = hasLines
      ? lines.map((l) => ({
          categoryId: l.categoryId || null,
          amountMinor: parseMoney(l.amount, household.currency),
          notes: l.notes,
          paidByUserId: l.paidByUserId || null,
        }))
      : [];
    if (hasLines) {
      if (
        parsedLines.length < 2 ||
        parsedLines.some((l) => l.amountMinor === null || l.amountMinor === 0 || Math.sign(l.amountMinor) !== Math.sign(amountMinor))
      ) {
        setAmountError("Give each split line an amount with the same sign as the total.");
        return;
      }
      const lineSum = parsedLines.reduce((sum, l) => sum + (l.amountMinor ?? 0), 0);
      if (lineSum !== amountMinor) {
        setAmountError(
          `Split lines add up to ${formatMoney(lineSum, household.currency)}, which doesn't match ${formatMoney(amountMinor, household.currency)}.`,
        );
        return;
      }
    }
    const currency = originalCurrency.trim().toUpperCase();
    const originalAmountMinor = foreign ? parseMoney(originalAmount, /^[A-Z]{3}$/.test(currency) ? currency : "EUR") : null;
    if (foreign && (originalAmountMinor === null || originalAmountMinor === 0)) {
      setAmountError(`Enter what it cost in ${currency || "the other currency"}, or untick "Paid in another currency".`);
      return;
    }
    setAmountError(null);
    save.mutate(
      {
        id: expense?.id,
        input: {
          date,
          amountMinor,
          merchant,
          categoryId: hasLines ? null : categoryId || null,
          accountId: accountId || null,
          paidByUserId: hasLines ? (mixed ? null : lineOwners[0] || null) : paidByUserId || null,
          tripId: tripId || null,
          originalAmountMinor: foreign ? originalAmountMinor : null,
          originalCurrency: foreign ? currency : null,
          notes,
          split,
          createsDebt,
          lines: hasLines
            ? parsedLines.map((l) => ({ categoryId: l.categoryId, amountMinor: l.amountMinor!, notes: l.notes, paidByUserId: l.paidByUserId }))
            : [],
          refundOfId: refundOfId && amountMinor < 0 ? refundOfId : null,
          version: expense?.version,
          bankRows: expense ? [] : (bankRows ?? []),
        },
        previous: expense ? expenseToInput(expense) : undefined,
      },
      {
        onSuccess: (saved) => {
          onSaved?.(saved);
          if (expense || once) {
            onDone();
            return;
          }
          // Stay open for the next expense, keeping date, category, account and payer.
          setLastAdded(`Added ${saved.merchant || "expense"} · ${formatMoney(saved.amountMinor, household.currency)}`);
          setAmount("");
          setOriginalAmount("");
          setMerchant("");
          setNotes("");
          setRefundOfId("");
          setHasLines(false);
          const keep = mixed ? "" : owner;
          setPaidByUserId(keep);
          setLines([
            { categoryId: "", amount: "", notes: "", paidByUserId: keep },
            { categoryId: "", amount: "", notes: "", paidByUserId: keep },
          ]);
          amountRef.current?.focus();
        },
      },
    );
  }

  function handleDelete() {
    if (!expense) return;
    remove.schedule({ id: expense.id, version: expense.version });
    onDone();
  }

  return (
    <form onSubmit={submit} className="flex flex-1 flex-col" aria-label={expense ? "Edit expense" : "Add expense"}>
      <SheetBody
        footer={
          <>
            {expense && (
              <Button type="button" variant="ghost" className="text-destructive" onClick={handleDelete} disabled={remove.isPending}>
                Delete
              </Button>
            )}
            <span className="flex-1" />
            <Button type="button" variant="outline" onClick={onDone}>
              {expense || once ? "Cancel" : "Done"}
            </Button>
            <SubmitButton disabled={save.isPending}>
              {expense ? "Save" : "Add expense"}
            </SubmitButton>
          </>
        }
      >
        <div className="grid grid-cols-2 gap-3">
          <Field label={`Amount (${household.currency})`} name="amountMinor" error={save.error} hint={amountError}>
            <Input
              ref={amountRef}
              data-autofocus
              inputMode="decimal"
              required
              placeholder="0.00"
              className="amount h-11 text-lg md:text-lg"
              value={amount}
              onChange={(e) => setAmount(e.target.value)}
              aria-invalid={amountError !== null}
            />
          </Field>
          <Field label="Date" name="date" error={save.error}>
            <Input type="date" required className="h-11" value={date} onChange={(e) => setDate(e.target.value)} />
          </Field>
        </div>
        <Field label="Merchant" name="merchant" error={save.error}>
          <Input
            list="expense-merchants"
            autoComplete="off"
            value={merchant}
            placeholder="Where you paid"
            onChange={(e) => changeMerchant(e.target.value)}
          />
        </Field>
        <datalist id="expense-merchants">
          {merchants.map((m) => (
            <option key={m.id} value={m.name} />
          ))}
        </datalist>
        {merchantHint && <p className="-mt-2 text-xs text-muted-foreground">{merchantHint}</p>}
        {showRefund && (
          <div className="flex flex-col gap-1.5">
            <Field label="Refund of" name="refundOfId" error={save.error}>
              <NativeSelect className="w-full" value={refundOfId} onChange={(e) => pickOriginal(e.target.value)}>
                <NativeSelectOption value="">Not a refund of an expense</NativeSelectOption>
                {refundOfId && !originals.some((e) => e.id === refundOfId) && (
                  <NativeSelectOption value={refundOfId}>An earlier expense</NativeSelectOption>
                )}
                {originals.map((e) => (
                  <NativeSelectOption key={e.id} value={e.id}>
                    {e.merchant || "Expense"} · {formatDay(e.date)} · {formatMoney(e.amountMinor, household.currency)}
                    {e.refundedMinor > 0 && ` (refunded ${formatMoney(e.refundedMinor, household.currency)})`}
                  </NativeSelectOption>
                ))}
              </NativeSelect>
            </Field>
            {!knownMerchant && <p className="text-xs text-muted-foreground">Pick the merchant first: the list holds its expenses.</p>}
            {original && onOpenExpense && (
              <Button type="button" variant="link" size="sm" className="h-auto self-start p-0" onClick={() => onOpenExpense(original)}>
                Open the original
              </Button>
            )}
          </div>
        )}
        {hasRefunds && expense && (
          <div className="flex flex-col gap-1 rounded-md bg-muted px-3 py-2 text-sm">
            <span>
              Refunded <span className="amount">{formatMoney(expense.refundedMinor, household.currency)}</span> · net{" "}
              <span className="amount">{formatMoney(expense.amountMinor - expense.refundedMinor, household.currency)}</span>
            </span>
            {refunds.map((r) => (
              <span key={r.id} className="flex items-center justify-between gap-2 text-xs text-muted-foreground">
                {formatDay(r.date)} · <span className="amount">{formatMoney(r.amountMinor, household.currency)}</span>
                {onOpenExpense && (
                  <Button type="button" variant="link" size="xs" className="h-auto p-0" onClick={() => onOpenExpense(r)}>
                    Open
                  </Button>
                )}
              </span>
            ))}
          </div>
        )}
        {!hasLines && (
          <Field label="Category" name="categoryId" error={save.error}>
            <NativeSelect className="w-full" value={categoryId} onChange={(e) => setCategoryId(e.target.value)}>
              <NativeSelectOption value="">Uncategorized</NativeSelectOption>
              {tree.map((parent) => (
                <NativeSelectOptGroup key={parent.id} label={parent.name}>
                  <NativeSelectOption value={parent.id}>{parent.name}</NativeSelectOption>
                  {parent.children.map((child) => (
                    <NativeSelectOption key={child.id} value={child.id}>
                      {parent.name} › {child.name}
                    </NativeSelectOption>
                  ))}
                </NativeSelectOptGroup>
              ))}
            </NativeSelect>
          </Field>
        )}
        <div className="flex items-center gap-2">
          <Checkbox
            id="expense-lines"
            checked={hasLines}
            onCheckedChange={(checked) => {
              const next = checked === true;
              setHasLines(next);
              if (next) {
                // The lines start as the expense's: its category on the first, its whose on all.
                setLines((prev) =>
                  prev.map((l, i) => ({
                    ...l,
                    paidByUserId,
                    categoryId: i === 0 && !l.categoryId && categoryId ? categoryId : l.categoryId,
                  })),
                );
              } else if (mixed) {
                setPaidByUserId("");
              } else {
                setPaidByUserId(owner);
              }
            }}
          />
          <Label htmlFor="expense-lines" className="font-normal">
            {members.length > 1 ? "Split into lines (categories or people)" : "Split across categories"}
          </Label>
        </div>
        {hasLines && (
          <Field label="Lines" name="lines" error={save.error}>
            <div className="flex flex-col gap-2 rounded-md border p-3">
              {lines.map((line, i) => (
                <div key={i} className="flex flex-col gap-1.5">
                  <div className="grid grid-cols-[1fr_7rem_auto] items-center gap-2">
                    <NativeSelect
                      aria-label={`Line ${i + 1} category`}
                      className="w-full"
                      value={line.categoryId}
                      onChange={(e) => updateLine(i, { categoryId: e.target.value })}
                    >
                      <NativeSelectOption value="">Uncategorized</NativeSelectOption>
                      {tree.map((parent) => (
                        <NativeSelectOptGroup key={parent.id} label={parent.name}>
                          <NativeSelectOption value={parent.id}>{parent.name}</NativeSelectOption>
                          {parent.children.map((child) => (
                            <NativeSelectOption key={child.id} value={child.id}>
                              {parent.name} › {child.name}
                            </NativeSelectOption>
                          ))}
                        </NativeSelectOptGroup>
                      ))}
                    </NativeSelect>
                    <Input
                      aria-label={`Line ${i + 1} amount`}
                      inputMode="decimal"
                      placeholder="0.00"
                      className="amount"
                      value={line.amount}
                      onChange={(e) => updateLine(i, { amount: e.target.value })}
                    />
                    <Button
                      type="button"
                      variant="ghost"
                      size="icon-sm"
                      aria-label={`Remove line ${i + 1}`}
                      disabled={lines.length <= 2}
                      onClick={() => removeLine(i)}
                    >
                      <X />
                    </Button>
                  </div>
                  <div className={members.length > 1 ? "grid grid-cols-[8rem_1fr] gap-2" : undefined}>
                    {members.length > 1 && (
                      <NativeSelect
                        aria-label={`Line ${i + 1} whose`}
                        className="w-full"
                        value={line.paidByUserId}
                        onChange={(e) => {
                          updateLine(i, { paidByUserId: e.target.value });
                          setOwnerPicked(true);
                        }}
                      >
                        <NativeSelectOption value="">Joint</NativeSelectOption>
                        {members.map((m) => (
                          <NativeSelectOption key={m.userId} value={m.userId}>
                            {m.displayName}
                          </NativeSelectOption>
                        ))}
                      </NativeSelect>
                    )}
                    <Input
                      aria-label={`Line ${i + 1} note`}
                      placeholder="Optional note for this line"
                      value={line.notes}
                      onChange={(e) => updateLine(i, { notes: e.target.value })}
                    />
                  </div>
                </div>
              ))}
              <div className="flex items-center justify-between pt-1">
                <Button type="button" variant="outline" size="sm" onClick={addLine}>
                  <Plus /> Add line
                </Button>
                <span className="amount text-xs text-muted-foreground">
                  {remainingMinor === null
                    ? `${formatMoney(linesTotalMinor, household.currency)} allocated`
                    : remainingMinor === 0
                      ? `Matches ${formatMoney(totalMinor!, household.currency)}`
                      : `${formatMoney(remainingMinor, household.currency)} left`}
                </span>
              </div>
            </div>
          </Field>
        )}
        <Field label="Account" name="accountId" error={save.error}>
          <NativeSelect className="w-full" value={accountId} onChange={(e) => changeAccount(e.target.value)}>
            <NativeSelectOption value="">None</NativeSelectOption>
            {accountOptions.map((a) => (
              <NativeSelectOption key={a.id} value={a.id}>
                {a.name}
              </NativeSelectOption>
            ))}
          </NativeSelect>
        </Field>
        {members.length > 1 && (
          <Field label="Whose" name="paidByUserId" error={save.error}>
            <NativeSelect
              className="w-full"
              value={owner}
              onChange={(e) => {
                if (e.target.value === MIXED) return;
                changeOwner(e.target.value);
                setOwnerPicked(true);
              }}
            >
              {mixed && <NativeSelectOption value={MIXED}>Different on each line</NativeSelectOption>}
              <NativeSelectOption value="">Joint</NativeSelectOption>
              {members.map((m) => (
                <NativeSelectOption key={m.userId} value={m.userId}>
                  {m.displayName}
                </NativeSelectOption>
              ))}
            </NativeSelect>
          </Field>
        )}
        {members.length > 1 && mismatch && (
          <div className="flex items-center gap-2">
            <Checkbox id="expense-debt" checked={createsDebt} onCheckedChange={(checked) => setCreatesDebt(checked === true)} />
            <Label htmlFor="expense-debt" className="font-normal">
              {debtLabel}
            </Label>
          </div>
        )}
        {members.length > 1 && (
          <div className="flex items-center gap-2">
            <Checkbox id="expense-split" checked={ownSplit} onCheckedChange={(checked) => setOwnSplit(checked === true)} />
            <Label htmlFor="expense-split" className="font-normal">
              Split this one differently
            </Label>
          </div>
        )}
        {ownSplit && <SplitEditor label="Shares of this expense" members={members} draft={splitDraft} onChange={setSplitDraft} />}
        {expense && expense.debts.length > 0 && (
          <p className="rounded-md bg-muted px-3 py-2 text-sm">
            {expense.debts.map((d) => `${owesLine(d, members)} ${formatMoney(d.amountMinor, household.currency)}`).join(" · ")}
          </p>
        )}
        {(trips.length > 0 || tripId) && (
          <Field label="Trip" name="tripId" error={save.error}>
            <NativeSelect className="w-full" value={tripId} onChange={(e) => setTripId(e.target.value)}>
              <NativeSelectOption value="">None</NativeSelectOption>
              {trips.map((t) => (
                <NativeSelectOption key={t.id} value={t.id}>
                  {t.name}
                </NativeSelectOption>
              ))}
            </NativeSelect>
          </Field>
        )}
        <div className="flex items-center gap-2">
          <Checkbox id="expense-foreign" checked={foreign} onCheckedChange={(checked) => setForeign(checked === true)} />
          <Label htmlFor="expense-foreign" className="font-normal">
            Paid in another currency
          </Label>
        </div>
        {foreign && (
          <div className="grid grid-cols-2 gap-3">
            <Field label="Amount paid" name="originalAmountMinor" error={save.error}>
              <Input
                inputMode="decimal"
                placeholder="0.00"
                className="amount"
                value={originalAmount}
                onChange={(e) => setOriginalAmount(e.target.value)}
              />
            </Field>
            <Field label="Currency" name="originalCurrency" error={save.error}>
              <Input
                maxLength={3}
                placeholder="EUR"
                value={originalCurrency}
                onChange={(e) => setOriginalCurrency(e.target.value.toUpperCase())}
              />
            </Field>
          </div>
        )}
        <Field label="Notes" name="notes" error={save.error}>
          <Input value={notes} onChange={(e) => setNotes(e.target.value)} />
        </Field>
        {orders.map((order) => (
          <section key={order.id} className="flex flex-col gap-1 text-sm" aria-label={`Items of order ${order.number}`}>
            <div className="flex items-center justify-between gap-2">
              <h3 className="font-medium">
                {order.merchant || order.shop} order {order.number}
              </h3>
              <span className="flex items-center gap-1">
                {/* One line per category and whose of the items: a split only once they go to two or more. */}
                {(order.split ?? []).length >= 2 && (
                  <Button
                    type="button"
                    variant="ghost"
                    size="sm"
                    title="Replace the category or lines with one line per category and whose of the items"
                    onClick={() => {
                      setHasLines(true);
                      setLines(
                        (order.split ?? []).map((l) => ({
                          categoryId: l.categoryId ?? "",
                          amount: l.amountMinor === 0 ? "" : toInputValue(l.amountMinor, household.currency),
                          notes: l.notes ?? "",
                          paidByUserId: l.paidByUserId ?? "",
                        })),
                      );
                    }}
                  >
                    Split by items
                  </Button>
                )}
                {order.linkedToExpense && (
                  <Button
                    type="button"
                    variant="ghost"
                    size="sm"
                    disabled={unlinkOrder.isPending}
                    onClick={() => unlinkOrder.mutate({ id: order.id, version: order.version, row: null })}
                  >
                    Not this expense
                  </Button>
                )}
              </span>
            </div>
            <ul className="flex flex-col divide-y text-muted-foreground">
              {orderLinesOf(order, expense?.id).map((item) => (
                <li key={item.id} className="flex items-center justify-between gap-3 py-1">
                  {item.kind === "item" && <ItemPicture item={item} className="size-8" />}
                  <span className="min-w-0 flex-1">
                    {item.quantity !== 1 && `${item.quantity}× `}
                    {item.name}
                  </span>
                  <span className="amount shrink-0">{formatMoney(item.amountMinor, order.currency)}</span>
                </li>
              ))}
            </ul>
            {(order.expenseIds ?? []).length > 1 && (
              <p className="text-xs text-muted-foreground">
                Paid together with {(order.expenseIds ?? []).length - 1} other{" "}
                {(order.expenseIds ?? []).length === 2 ? "expense" : "expenses"}
                {orderLinesOf(order, expense?.id).length < order.items.length &&
                  ((order.expenseIds ?? []).length === 2 ? ", which holds the rest of its items" : ", which hold the rest of its items")}
                .
              </p>
            )}
          </section>
        ))}
        <ErrorText error={unlinkOrder.error} />
        <FormError error={save.error} fields={FIELDS} />
        <ErrorText error={remove.error} />
        {lastAdded && !save.error && (
          <p className="rounded-md bg-muted px-3 py-2 text-sm" role="status">
            {lastAdded}
          </p>
        )}
      </SheetBody>
    </form>
  );
}

/**
 * The lines of [order] to list on expense [expenseId]: of an order paid by several expenses, the ones that fell to
 * this expense (each expense is what its lines add up to), or all of them when the server couldn't tell.
 */
function orderLinesOf(order: Order, expenseId: string | undefined): Order["items"] {
  if ((order.expenseIds ?? []).length < 2 || !expenseId) return order.items;
  const own = order.items.filter((i) => i.expenseId === expenseId);
  return own.length > 0 ? own : order.items;
}
