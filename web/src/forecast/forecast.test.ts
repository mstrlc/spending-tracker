import { expect, test } from "vitest";
import { hasIncomeAhead, isOver, reachedByMonth } from "./forecast";

const once = { date: "2027-03-05", intervalMonths: null, lastDate: null };
const monthly = { date: "2027-01-15", intervalMonths: 1, lastDate: null };

test("what has nothing left to come is over", () => {
  expect(isOver(once, "2027-03-04")).toBe(false);
  // The server counts only what comes after today.
  expect(isOver(once, "2027-03-05")).toBe(true);
  expect(isOver(monthly, "2030-01-01")).toBe(false);
  expect(isOver({ ...monthly, lastDate: "2027-06-30" }, "2027-07-01")).toBe(true);
});

test("income that has ended doesn't count as income ahead", () => {
  const salary = { id: "p", kind: "income" as const, name: "Salary", amountMinor: 1, ownerUserId: null, goalId: null, notes: "", version: 1 };
  expect(hasIncomeAhead({ planned: [{ ...salary, ...monthly }] }, "2027-02-01")).toBe(true);
  expect(hasIncomeAhead({ planned: [{ ...salary, ...monthly, lastDate: "2027-01-31" }] }, "2027-02-01")).toBe(false);
  expect(hasIncomeAhead({ planned: [{ ...salary, ...monthly, kind: "expense" }] }, "2027-02-01")).toBe(false);
});

test("groups goals by the month they're reached", () => {
  const goal = (name: string, reachedMonth: string | null) => ({ goalId: name, name, reachedMonth, shortMonth: null, shortMinor: 0 });
  expect([...reachedByMonth([goal("Buffer", "2027-02"), goal("Car", null), goal("Trip", "2027-02")])]).toEqual([["2027-02", ["Buffer", "Trip"]]]);
});
