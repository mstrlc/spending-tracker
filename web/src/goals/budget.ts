import type { Expense, Goal, GoalLine, GoalLineInput } from "../api/types";
import type { Tone } from "../chips";

/** Where a line stands, the most telling thing first; null while it's only planned. */
export function lineState(line: GoalLine, today: string): { label: string; tone?: Tone } | null {
  if (line.settled) return { label: "Settled", tone: "income" };
  if (line.expectedMinor > line.plannedMinor) return { label: "Over", tone: "danger" };
  if (line.paidMinor > 0 && line.paidMinor >= line.expectedMinor) return { label: "Paid", tone: "income" };
  if (line.dueDate !== null && line.dueDate < today) return { label: "Overdue", tone: "warning" };
  if (line.agreedMinor !== null) return { label: "Agreed" };
  return null;
}

export const totals = (lines: GoalLine[]) => ({
  planned: lines.reduce((sum, l) => sum + l.plannedMinor, 0),
  expected: lines.reduce((sum, l) => sum + l.expectedMinor, 0),
  paid: lines.reduce((sum, l) => sum + l.paidMinor, 0),
});

export function lineToInput(line: GoalLine, changes: Partial<GoalLineInput> = {}): GoalLineInput {
  return {
    name: line.name,
    plannedMinor: line.plannedMinor,
    agreedMinor: line.agreedMinor,
    dueDate: line.dueDate,
    settled: line.settled,
    notes: line.notes,
    version: line.version,
    ...changes,
  };
}

/** The expenses that could pay for a line: real spending no budget line of [goals] has yet, matching [search]. */
export function linkable(expenses: Expense[], goals: Goal[], search: string): Expense[] {
  const taken = new Set(goals.flatMap((g) => g.lines.flatMap((l) => l.expenses.map((e) => e.expenseId))));
  const wanted = search.trim().toLowerCase();
  return expenses.filter(
    (e) =>
      !taken.has(e.id) &&
      e.refundOfId === null &&
      e.amountMinor > 0 &&
      (wanted === "" || e.merchant.toLowerCase().includes(wanted) || e.notes.toLowerCase().includes(wanted)),
  );
}
