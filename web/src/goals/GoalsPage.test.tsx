import { afterEach, expect, test, vi } from "vitest";
import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { Route, Routes } from "react-router";
import type { Goal, GoalsOverview } from "../api/types";
import { DialogsProvider } from "../dialogs";
import { HouseholdLayout } from "../households/HouseholdPages";
import { renderWithProviders, stubApi } from "../test-utils";
import { GoalsPage } from "./GoalsPage";

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const car: Goal = {
  id: "g1",
  name: "Next car",
  status: "active",
  priority: "normal",
  targetMinor: 280_000_00,
  targetMonths: null,
  targetDate: "2099-01-01",
  monthlyMinor: 5_900_00,
  ownerUserId: null,
  notes: "",
  version: 3,
  allocations: [{ accountId: "a1", amountMinor: 70_000_00 }],
  savedMinor: 70_000_00,
  paidMinor: 0,
  claims: [{ accountId: "a1", amountMinor: 70_000_00 }],
  lines: [],
  remainingMinor: 210_000_00,
  neededMonthlyMinor: 6_000_00,
  expectedMonth: "2099-03",
  health: "behind",
};

const overview: GoalsOverview = {
  goals: [car],
  liquidMinor: 50_000_00,
  assignedMinor: 70_000_00,
  unassignedMinor: -20_000_00,
  monthlyMinor: 5_900_00,
  typicalSpendingMinor: 40_000_00,
  accounts: [{ accountId: "a1", valueMinor: 50_000_00, assignedMinor: 70_000_00, freeMinor: -20_000_00 }],
};

function renderGoals(data: GoalsOverview, extra: Parameters<typeof stubApi>[0] = {}) {
  stubApi({
    "GET /api/auth/me": () => Response.json({ id: "u1", email: "a@example.com", displayName: "Alice" }),
    "GET /api/households": () => Response.json([{ id: "h1", name: "Home", currency: "CZK", role: "owner", debtsFrom: null, jointFunding: "pot" }]),
    "GET /api/households/h1/members": () => Response.json([{ userId: "u1", displayName: "Alice", role: "owner", hasLogin: true, legalName: "" }]),
    "GET /api/households/h1/accounts": () =>
      Response.json([{ id: "a1", name: "Savings", ownerUserId: null, status: "active", version: 1, kind: "savings", iban: null, interestTaxPercent: 15, cards: [] }]),
    "GET /api/households/h1/goals": () => Response.json(data),
    ...extra,
  });
  renderWithProviders(
    <DialogsProvider>
      <Routes>
        <Route path="/h/:householdId" element={<HouseholdLayout />}>
          <Route path="goals" element={<GoalsPage />} />
        </Route>
      </Routes>
    </DialogsProvider>,
    "/h/h1/goals",
  );
}

test("shows progress, a plan that's too small, and goals claiming more than there is", async () => {
  renderGoals(overview);
  expect(await screen.findByText("Next car")).toBeTruthy();
  expect(screen.getByText("Behind")).toBeTruthy();
  expect(screen.getByRole("progressbar", { name: "Next car saved" }).getAttribute("aria-valuenow")).toBe("25");
  expect(screen.getByText(/claim more than you have/)).toBeTruthy();
});

test("adds a buffer in months of spending with money assigned to it", async () => {
  let sent: Record<string, unknown> | null = null;
  renderGoals({ ...overview, goals: [] }, {
    "POST /api/households/h1/goals": async (request) => {
      sent = await request.json();
      return Response.json({ ...car, id: "g2", version: 1 }, { status: 201 });
    },
  });
  await screen.findByText("No goals yet");
  fireEvent.click(screen.getByRole("button", { name: "Add" }));
  const form = within(await screen.findByRole("form", { name: "Add goal" }));
  fireEvent.change(form.getByLabelText("Name"), { target: { value: "Buffer" } });
  fireEvent.change(form.getByLabelText("Target"), { target: { value: "months" } });
  fireEvent.click(form.getByRole("button", { name: "Assign money" }));
  fireEvent.change(form.getByLabelText("Account 1"), { target: { value: "a1" } });
  fireEvent.change(form.getByLabelText("Assigned from account 1"), { target: { value: "1000" } });
  fireEvent.click(form.getByRole("button", { name: "Add" }));
  await waitFor(() =>
    expect(sent).toMatchObject({ name: "Buffer", targetMinor: null, targetMonths: 6, allocations: [{ accountId: "a1", amountMinor: 1_000_00 }] }),
  );
});

test("assigning a month's money adds to what the account already gives", async () => {
  let sent: Record<string, unknown> | null = null;
  renderGoals(overview, {
    "PUT /api/households/h1/goals/g1": async (request) => {
      sent = await request.json();
      return Response.json({ ...car, version: 4 });
    },
  });
  await screen.findByText("Next car");
  fireEvent.keyDown(screen.getByRole("button", { name: "Actions for Next car" }), { key: "Enter" });
  fireEvent.click(await screen.findByRole("menuitem", { name: "Assign money…" }));
  const form = within(await screen.findByRole("form", { name: "Money for Next car" }));
  // The planned amount and the account it's already in are filled in.
  fireEvent.click(form.getByRole("button", { name: "Assign" }));
  await waitFor(() => expect(sent).toMatchObject({ targetMinor: 280_000_00, version: 3, allocations: [{ accountId: "a1", amountMinor: 75_900_00 }] }));
});
