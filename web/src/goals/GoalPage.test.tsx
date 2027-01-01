import { afterEach, expect, test, vi } from "vitest";
import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { Route, Routes } from "react-router";
import type { Goal, GoalLine, GoalsOverview } from "../api/types";
import { DialogsProvider } from "../dialogs";
import { HouseholdLayout } from "../households/HouseholdPages";
import { renderWithProviders, stubApi } from "../test-utils";
import { GoalPage } from "./GoalPage";

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const venue: GoalLine = {
  id: "l1", name: "Venue", plannedMinor: 100_000_00, agreedMinor: 110_000_00, dueDate: "2099-08-01", settled: false, notes: "", version: 2,
  paidMinor: 20_000_00, expectedMinor: 110_000_00,
  expenses: [{ expenseId: "e1", date: "2026-12-20", merchant: "Old Mill", amountMinor: 20_000_00 }],
};

const wedding: Goal = {
  id: "g1", name: "Wedding", status: "active", priority: "high", targetMinor: 100_000_00, targetMonths: null, targetDate: "2099-09-04",
  monthlyMinor: 0, ownerUserId: null, notes: "", version: 1, allocations: [{ accountId: null, amountMinor: 70_000_00 }], savedMinor: 70_000_00,
  paidMinor: 20_000_00, claims: [{ accountId: null, amountMinor: 50_000_00 }], lines: [venue], remainingMinor: 30_000_00,
  neededMonthlyMinor: 1_00, expectedMonth: null, health: "open",
};

const overview: GoalsOverview = {
  goals: [wedding], liquidMinor: 80_000_00, assignedMinor: 50_000_00, unassignedMinor: 30_000_00, monthlyMinor: 0, typicalSpendingMinor: null, accounts: [],
};

function renderGoal(extra: Parameters<typeof stubApi>[0] = {}) {
  stubApi({
    "GET /api/auth/me": () => Response.json({ id: "u1", email: "a@example.com", displayName: "Alice" }),
    "GET /api/households": () => Response.json([{ id: "h1", name: "Home", currency: "CZK", role: "owner", debtsFrom: null, jointFunding: "pot" }]),
    "GET /api/households/h1/members": () => Response.json([{ userId: "u1", displayName: "Alice", role: "owner", hasLogin: true, legalName: "" }]),
    "GET /api/households/h1/accounts": () => Response.json([]),
    "GET /api/households/h1/goals": () => Response.json(overview),
    ...extra,
  });
  renderWithProviders(
    <DialogsProvider>
      <Routes>
        <Route path="/h/:householdId" element={<HouseholdLayout />}>
          <Route path="goals/:goalId" element={<GoalPage />} />
        </Route>
      </Routes>
    </DialogsProvider>,
    "/h/h1/goals/g1",
  );
}

test("shows a line over its cap and a budget over the target", async () => {
  renderGoal();
  expect(await screen.findByText("Venue")).toBeTruthy();
  expect(screen.getByText("Over")).toBeTruthy();
  expect(screen.getByText(/more than the goal's target/)).toBeTruthy();
  expect(screen.getByText("Left to pay")).toBeTruthy();
});

test("adds a line with its cap", async () => {
  let sent: Record<string, unknown> | null = null;
  renderGoal({
    "POST /api/households/h1/goals/g1/lines": async (request) => {
      sent = await request.json();
      return Response.json({ ...venue, id: "l2", version: 1 }, { status: 201 });
    },
  });
  fireEvent.click(await screen.findByRole("button", { name: "Add line" }));
  const form = within(await screen.findByRole("form", { name: "Add budget line" }));
  fireEvent.change(form.getByLabelText("Name"), { target: { value: "Photographer" } });
  fireEvent.change(form.getByLabelText("At most (CZK)"), { target: { value: "30000" } });
  fireEvent.click(form.getByRole("button", { name: "Add" }));
  await waitFor(() => expect(sent).toMatchObject({ name: "Photographer", plannedMinor: 30_000_00, agreedMinor: null, dueDate: null, settled: false }));
});

test("links an expense that paid for a line, and takes one off", async () => {
  const sent: unknown[] = [];
  const answer = (id: string) => async (request: Request) => {
    sent.push([id, await request.json()]);
    return new Response(null, { status: 204 });
  };
  const photographer = { id: "e2", date: "2027-01-10", amountMinor: 5_000_00, merchant: "Foto Novak", notes: "", refundOfId: null, refundedMinor: 0 };
  renderGoal({
    "GET /api/households/h1/expenses": () => Response.json([photographer]),
    "PUT /api/households/h1/goal-expenses/e2": answer("e2"),
    "PUT /api/households/h1/goal-expenses/e1": answer("e1"),
  });
  fireEvent.click(await screen.findByRole("button", { name: "Payments for Venue" }));
  fireEvent.click(await screen.findByRole("button", { name: "Add Foto Novak" }));
  await waitFor(() => expect(sent).toEqual([["e2", { lineId: "l1" }]]));
  await waitFor(() => expect(screen.getByRole<HTMLButtonElement>("button", { name: "Remove Old Mill" }).disabled).toBe(false));
  fireEvent.click(screen.getByRole("button", { name: "Remove Old Mill" }));
  await waitFor(() => expect(sent[1]).toEqual(["e1", { lineId: null }]));
});
