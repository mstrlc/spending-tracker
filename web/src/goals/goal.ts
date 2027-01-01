import type { Goal, GoalHealth, GoalInput } from "../api/types";
import type { Tone } from "../chips";

export const HEALTH: Record<GoalHealth, { label: string; tone: Tone } | null> = {
  reached: { label: "Reached", tone: "income" },
  on_track: { label: "On track", tone: "income" },
  behind: { label: "Behind", tone: "warning" },
  overdue: { label: "Overdue", tone: "danger" },
  open: null,
  done: null,
};

export function goalToInput(g: Goal, changes: Partial<GoalInput> = {}): GoalInput {
  return {
    name: g.name,
    // A target in months comes back with the amount it works out to; only one of them is the setting.
    targetMinor: g.targetMonths === null ? g.targetMinor : null,
    targetMonths: g.targetMonths,
    targetDate: g.targetDate,
    monthlyMinor: g.monthlyMinor,
    status: g.status,
    priority: g.priority,
    ownerUserId: g.ownerUserId,
    notes: g.notes,
    allocations: g.allocations,
    version: g.version,
    ...changes,
  };
}

/** How full the goal is, 0–100, rounded down so 99.9% doesn't read as reached. */
export function percentSaved(goal: Pick<Goal, "savedMinor" | "targetMinor">): number | null {
  if (!goal.targetMinor) return null;
  return Math.min(100, Math.floor((goal.savedMinor / goal.targetMinor) * 100));
}

/** What [remainingMinor] takes a month by [date], counted like the server: calendar months, at least one. */
export function neededMonthly(remainingMinor: number, date: string, today: string): number | null {
  if (remainingMinor <= 0 || !date || date < today) return null;
  const [y, m] = date.split("-").map(Number);
  const [ty, tm] = today.split("-").map(Number);
  return Math.ceil(remainingMinor / Math.max(1, (y - ty) * 12 + m - tm));
}

/**
 * The goal's allocations with [deltaMinor] more (or, negative, less) from one account (null: any account).
 * Null when more would be taken back than is assigned from it.
 */
export function withMoney(goal: Pick<Goal, "allocations">, accountId: string | null, deltaMinor: number): Goal["allocations"] | null {
  const amountMinor = (goal.allocations.find((a) => a.accountId === accountId)?.amountMinor ?? 0) + deltaMinor;
  if (amountMinor < 0) return null;
  const others = goal.allocations.filter((a) => a.accountId !== accountId);
  return amountMinor === 0 ? others : [...others, { accountId, amountMinor }];
}
