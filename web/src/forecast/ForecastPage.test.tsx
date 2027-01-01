import { afterEach, expect, test, vi } from "vitest";
import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { Route, Routes } from "react-router";
import type { Forecast, ForecastMonth, PlannedItem } from "../api/types";
import { DialogsProvider } from "../dialogs";
import { HouseholdLayout } from "../households/HouseholdPages";
import { renderWithProviders, stubApi } from "../test-utils";
import { ForecastPage } from "./ForecastPage";

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const month = (name: string, endMinor: number, goalsMinor: number): ForecastMonth => ({
  month: name,
  incomeMinor: 0,
  recurringMinor: 1_000_00,
  otherSpendingMinor: 2_000_00,
  investedMinor: 0,
  plannedMinor: 0,
  cardsMinor: 0,
  endMinor,
  lowMinor: null,
  highMinor: null,
  goalsMinor,
  freeMinor: endMinor - goalsMinor,
});

const salary: PlannedItem = {
  id: "p1",
  kind: "income",
  name: "Salary",
  amountMinor: 40_000_00,
  date: "2090-01-15",
  intervalMonths: 1,
  lastDate: null,
  ownerUserId: "u1",
  goalId: null,
  notes: "",
  version: 2,
};

const forecast: Forecast = {
  startMinor: 50_000_00,
  months: [month("2090-01", 47_000_00, 40_000_00), month("2090-02", 44_000_00, 45_000_00)],
  goals: [{ goalId: "g1", name: "Next car", reachedMonth: null, shortMonth: "2090-02", shortMinor: 1_000_00 }],
  shortMonth: "2090-02",
  emptyMonth: null,
  otherSpendingMinor: 2_000_00,
  basedOnMonths: 6,
  planned: [salary],
  goalPayments: [],
};

function renderForecast(data: Forecast, extra: Parameters<typeof stubApi>[0] = {}) {
  stubApi({
    "GET /api/auth/me": () => Response.json({ id: "u1", email: "a@example.com", displayName: "Alice" }),
    "GET /api/households": () => Response.json([{ id: "h1", name: "Home", currency: "CZK", role: "owner", debtsFrom: null, jointFunding: "pot" }]),
    "GET /api/households/h1/members": () => Response.json([{ userId: "u1", displayName: "Alice", role: "owner", hasLogin: true, legalName: "" }]),
    "GET /api/households/h1/goals": () =>
      Response.json({ goals: [], liquidMinor: null, assignedMinor: 0, unassignedMinor: null, monthlyMinor: 0, typicalSpendingMinor: null, accounts: [] }),
    "GET /api/households/h1/forecast": () => Response.json(data),
    ...extra,
  });
  renderWithProviders(
    <DialogsProvider>
      <Routes>
        <Route path="/h/:householdId" element={<HouseholdLayout />}>
          <Route path="forecast" element={<ForecastPage />} />
        </Route>
      </Routes>
    </DialogsProvider>,
    "/h/h1/forecast",
  );
}

test("says when the goals' plans stop fitting", async () => {
  renderForecast(forecast);
  expect(await screen.findByText(/your goals claim more than there will be/)).toBeTruthy();
  expect(screen.getByText(/Short from/)).toBeTruthy();
  expect(screen.queryByText(/No income is planned/)).toBeNull();
});

test("plans a one-off expense, after warning that no income is planned", async () => {
  let sent: Record<string, unknown> | null = null;
  renderForecast({ ...forecast, planned: [] }, {
    "POST /api/households/h1/planned-items": async (request) => {
      sent = await request.json();
      return Response.json({ ...salary, id: "p2", version: 1 }, { status: 201 });
    },
  });
  expect(await screen.findByText(/No income is planned/)).toBeTruthy();
  fireEvent.click(screen.getByRole("button", { name: "Plan money" }));
  const form = within(await screen.findByRole("form", { name: "Add planned item" }));
  fireEvent.change(form.getByLabelText("What"), { target: { value: "expense" } });
  fireEvent.change(form.getByLabelText("Name"), { target: { value: "Holiday" } });
  fireEvent.change(form.getByLabelText("Amount (CZK)"), { target: { value: "30000" } });
  fireEvent.change(form.getByLabelText("How often"), { target: { value: "" } });
  fireEvent.change(form.getByLabelText("On"), { target: { value: "2090-07-01" } });
  fireEvent.click(form.getByRole("button", { name: "Add" }));
  await waitFor(() =>
    expect(sent).toMatchObject({ kind: "expense", name: "Holiday", amountMinor: 30_000_00, date: "2090-07-01", intervalMonths: null, lastDate: null }),
  );
});

test("without any balance there's nothing to start from", async () => {
  renderForecast({ ...forecast, startMinor: null, months: [], goals: [], shortMonth: null });
  expect(await screen.findByText(/No account has a balance yet/)).toBeTruthy();
  expect(screen.getByText("Salary")).toBeTruthy();
});
