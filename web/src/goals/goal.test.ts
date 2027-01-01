import { expect, test } from "vitest";
import { neededMonthly, percentSaved, withMoney } from "./goal";

test("works out what a date needs like the server does", () => {
  expect(neededMonthly(280_000, "2031-01-01", "2027-01-01")).toBe(5_834);
  expect(neededMonthly(1_000, "2027-01-20", "2027-01-01")).toBe(1_000);
  expect(neededMonthly(1_000, "2026-12-31", "2027-01-01")).toBeNull();
  expect(neededMonthly(0, "2031-01-01", "2027-01-01")).toBeNull();
});

test("doesn't round up to reached", () => {
  expect(percentSaved({ savedMinor: 999, targetMinor: 1000 })).toBe(99);
  expect(percentSaved({ savedMinor: 2000, targetMinor: 1000 })).toBe(100);
  expect(percentSaved({ savedMinor: 5, targetMinor: null })).toBeNull();
});

test("adds to, takes from and empties an account's part", () => {
  const goal = { allocations: [{ accountId: "a1", amountMinor: 100 }, { accountId: null, amountMinor: 50 }] };
  expect(withMoney(goal, "a1", 20)).toEqual([{ accountId: null, amountMinor: 50 }, { accountId: "a1", amountMinor: 120 }]);
  expect(withMoney(goal, null, -50)).toEqual([{ accountId: "a1", amountMinor: 100 }]);
  expect(withMoney(goal, "a2", 5)).toHaveLength(3);
  expect(withMoney(goal, "a1", -101)).toBeNull();
});
