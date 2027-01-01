import { expect, test } from "vitest";
import type { Expense, Goal, GoalLine } from "../api/types";
import { lineState, linkable } from "./budget";

const line: GoalLine = {
  id: "l1", name: "Venue", plannedMinor: 100, agreedMinor: null, dueDate: null, settled: false, notes: "", version: 1,
  paidMinor: 0, expectedMinor: 100, expenses: [],
};
const label = (changes: Partial<GoalLine>) => lineState({ ...line, ...changes }, "2027-02-01")?.label ?? null;

test("says the most telling thing about a line", () => {
  expect(label({})).toBeNull();
  expect(label({ agreedMinor: 90, expectedMinor: 90 })).toBe("Agreed");
  expect(label({ agreedMinor: 120, expectedMinor: 120, paidMinor: 120 })).toBe("Over");
  expect(label({ agreedMinor: 90, expectedMinor: 90, paidMinor: 90, dueDate: "2027-01-01" })).toBe("Paid");
  expect(label({ dueDate: "2027-01-31", paidMinor: 10 })).toBe("Overdue");
  expect(label({ dueDate: "2027-02-01" })).toBeNull();
  expect(label({ settled: true, expectedMinor: 120 })).toBe("Settled");
});

test("offers spending no goal has yet, and no refunds", () => {
  const expense = (id: string, changes: Partial<Expense> = {}) =>
    ({ id, merchant: "Old Mill", notes: "", amountMinor: 10, refundOfId: null, ...changes }) as Expense;
  const taken = { lines: [{ ...line, expenses: [{ expenseId: "e1", date: "2027-01-01", merchant: "", amountMinor: 10 }] }] } as Goal;
  const all = [expense("e1"), expense("e2"), expense("e3", { amountMinor: -10, refundOfId: "e2" }), expense("e4", { merchant: "Albert", notes: "for the mill" })];
  expect(linkable(all, [taken], "").map((e) => e.id)).toEqual(["e2", "e4"]);
  expect(linkable(all, [taken], "MILL").map((e) => e.id)).toEqual(["e2", "e4"]);
  expect(linkable(all, [taken], "old").map((e) => e.id)).toEqual(["e2"]);
});
