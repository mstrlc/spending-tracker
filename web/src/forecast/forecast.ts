import type { Forecast, GoalForecast, PlannedItem, PlannedItemInput } from "../api/types";
import { formatDate } from "../lib/dates";

export const INTERVALS: { value: number; label: string }[] = [
  { value: 1, label: "Every month" },
  { value: 2, label: "Every 2 months" },
  { value: 3, label: "Every 3 months" },
  { value: 6, label: "Every 6 months" },
  { value: 12, label: "Every year" },
];

/** "15 Jan 2027", "Every month from 15 Jan 2027 until 30 Jun 2027". */
export function describeWhen(item: Pick<PlannedItem, "date" | "intervalMonths" | "lastDate">): string {
  if (item.intervalMonths === null) return formatDate(item.date);
  const every = INTERVALS.find((i) => i.value === item.intervalMonths)?.label ?? `Every ${item.intervalMonths} months`;
  return `${every} from ${formatDate(item.date)}${item.lastDate ? ` until ${formatDate(item.lastDate)}` : ""}`;
}

/** Nothing of it is still to come after [today], so the forecast no longer counts it. */
export function isOver(item: Pick<PlannedItem, "date" | "intervalMonths" | "lastDate">, today: string): boolean {
  const last = item.intervalMonths === null ? item.date : item.lastDate;
  return last !== null && last <= today;
}

export function itemToInput(item: PlannedItem): PlannedItemInput {
  return {
    kind: item.kind,
    name: item.name,
    amountMinor: item.amountMinor,
    date: item.date,
    intervalMonths: item.intervalMonths,
    lastDate: item.lastDate,
    ownerUserId: item.ownerUserId,
    goalId: item.goalId,
    notes: item.notes,
    version: item.version,
  };
}

/** The goals fully there by each month's end, by the month they first are. */
export function reachedByMonth(goals: GoalForecast[]): Map<string, string[]> {
  const reached = new Map<string, string[]>();
  for (const goal of goals) {
    if (goal.reachedMonth) reached.set(goal.reachedMonth, [...(reached.get(goal.reachedMonth) ?? []), goal.name]);
  }
  return reached;
}

/** Whether any income is still expected; without it the forecast can only fall. */
export const hasIncomeAhead = (forecast: Pick<Forecast, "planned">, today: string): boolean =>
  forecast.planned.some((p) => p.kind === "income" && !isOver(p, today));
