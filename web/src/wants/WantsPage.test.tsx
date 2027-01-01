import { afterEach, expect, test, vi } from "vitest";
import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { Route, Routes } from "react-router";
import type { Want, WantsOverview } from "../api/types";
import { DialogsProvider } from "../dialogs";
import { HouseholdLayout } from "../households/HouseholdPages";
import { renderWithProviders, stubApi } from "../test-utils";
import { WantsPage } from "./WantsPage";
import { expenseFrom, pictureUrl, sortWants } from "./wants";

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const want = (over: Partial<Want>): Want => ({
  id: "w1",
  name: "Radar",
  url: "https://shop.cz/radar",
  imageUrl: "",
  shop: "Bikes",
  priceMinor: 3_349_00,
  categoryId: null,
  ownerUserId: "u1",
  notes: "",
  status: "wanted",
  version: 3,
  fit: "now",
  fitMonth: null,
  ...over,
});

const overview: WantsOverview = {
  wants: [
    want({}),
    want({ id: "w2", name: "Espresso machine", ownerUserId: null, priceMinor: 12_990_00, fit: "later", fitMonth: "2090-06" }),
    want({ id: "w3", name: "Lamp", status: "bought", fit: null }),
  ],
  freeMinor: 5_000_00,
  lowestMonth: null,
  totalMinor: 16_339_00,
  totalFit: "not_within_year",
  totalFitMonth: null,
  hasGoals: true,
  hasPlannedIncome: true,
};

const H = "/api/households/h1";

function renderWants(data: WantsOverview, extra: Parameters<typeof stubApi>[0] = {}) {
  stubApi({
    "GET /api/auth/me": () => Response.json({ id: "u1", email: "a@example.com", displayName: "Alice" }),
    "GET /api/households": () => Response.json([{ id: "h1", name: "Home", currency: "CZK", role: "owner", debtsFrom: null, jointFunding: "pot" }]),
    [`GET ${H}/members`]: () =>
      Response.json([
        { userId: "u1", displayName: "Alice", role: "owner", hasLogin: true, legalName: "" },
        { userId: "u2", displayName: "Bob", role: "member", hasLogin: true, legalName: "" },
      ]),
    [`GET ${H}/merchants`]: () => Response.json([{ id: "m1", name: "Bikes", defaultCategoryId: "c1" }]),
    [`GET ${H}/categories`]: () => Response.json([{ id: "c1", name: "Sports", parentId: null, kind: "consumption", archived: false, position: 0, version: 1 }]),
    [`GET ${H}/accounts`]: () => Response.json([]),
    [`GET ${H}/trips`]: () => Response.json([]),
    [`GET ${H}/wants`]: () => Response.json(data),
    ...extra,
  });
  renderWithProviders(
    <DialogsProvider>
      <Routes>
        <Route path="/h/:householdId" element={<HouseholdLayout />}>
          <Route path="wants" element={<WantsPage />} />
        </Route>
      </Routes>
    </DialogsProvider>,
    "/h/h1/wants",
  );
}

test("says when each fits, and filters by whom it's for", async () => {
  renderWants(overview);
  expect(await screen.findByText("Fits now")).toBeTruthy();
  expect(screen.getByText(/By the end of June 2090/)).toBeTruthy();
  expect(screen.getByText("Not within a year")).toBeTruthy();
  expect(screen.queryByText("Lamp")).toBeNull();
  expect(screen.queryByText(/so all your savings count/)).toBeNull();
  await screen.findByRole("option", { name: "Bob" });
  fireEvent.change(screen.getByLabelText("For"), { target: { value: "joint" } });
  expect(screen.queryByText("Radar")).toBeNull();
  expect(screen.getByText("Espresso machine")).toBeTruthy();
});

test("warns when the answers rest on no goals and no income", async () => {
  renderWants({ ...overview, hasGoals: false, hasPlannedIncome: false });
  expect(await screen.findByText(/so all your savings count as free/)).toBeTruthy();
  expect(screen.getByText(/No income is planned/)).toBeTruthy();
});

test("bought it opens the filled-in expense, and saving it marks the want bought", async () => {
  let expense: Record<string, unknown> | null = null;
  let saved: Record<string, unknown> | null = null;
  renderWants(overview, {
    [`POST ${H}/expenses`]: async (request) => {
      expense = await request.json();
      return Response.json({ ...expense, id: "e1", version: 1 }, { status: 201 });
    },
    [`PUT ${H}/wants/w1`]: async (request) => {
      saved = await request.json();
      return Response.json(want({ status: "bought", fit: null, version: 4 }));
    },
  });
  fireEvent.click(await screen.findByRole("button", { name: "Bought Radar" }));
  const form = within(await screen.findByRole("form", { name: "Add expense" }));
  expect(saved).toBeNull();
  fireEvent.click(form.getByRole("button", { name: /Add expense/ }));
  await waitFor(() => expect(saved).toMatchObject({ name: "Radar", status: "bought", version: 3 }));
  expect(expense).toMatchObject({ amountMinor: 3_349_00, merchant: "Bikes", categoryId: "c1", paidByUserId: "u1", notes: "Radar" });
  await waitFor(() => expect(screen.queryByRole("form", { name: "Add expense" })).toBeNull());
});

test("a link fills in the form, and a page that can't be read says so", async () => {
  let sent: Record<string, unknown> | null = null;
  let readable = false;
  renderWants({ ...overview, wants: [], totalMinor: 0, totalFit: null }, {
    [`POST ${H}/wants/preview`]: () =>
      readable
        ? Response.json({
            url: "https://shop.de/h", name: "Helmet", imageUrl: "https://shop.de/h.jpg", shop: "Shop",
            priceMinor: 2_500_00, originalPriceMinor: 100_00, originalCurrency: "EUR",
          })
        : Response.json({ code: "unreadable_page", message: "Couldn't reach that page", field: "url" }, { status: 400 }),
    [`POST ${H}/wants`]: async (request) => {
      sent = await request.json();
      return Response.json(want({ id: "w9" }), { status: 201 });
    },
  });
  await screen.findByText("Nothing wanted yet");
  fireEvent.click(screen.getByRole("button", { name: "Add" }));
  const form = within(await screen.findByRole("form", { name: "Add want" }));
  fireEvent.change(form.getByLabelText("Link (optional)"), { target: { value: "https://shop.de/h?gclid=1" } });
  fireEvent.click(form.getByRole("button", { name: "Fill in" }));
  expect(await form.findByText("Couldn't reach that page")).toBeTruthy();
  readable = true;
  fireEvent.click(form.getByRole("button", { name: "Try again" }));
  expect(await form.findByText(/100.00.*there|there/)).toBeTruthy();
  fireEvent.click(form.getByRole("button", { name: /^Add/ }));
  await waitFor(() =>
    expect(sent).toMatchObject({ name: "Helmet", url: "https://shop.de/h", imageUrl: "https://shop.de/h.jpg", shop: "Shop", priceMinor: 2_500_00, status: "wanted" }),
  );
});

test("wants without a price sort last, and one without a shop is an expense of its own name", () => {
  const list = [want({ id: "a", priceMinor: null }), want({ id: "b", priceMinor: 5 }), want({ id: "c", priceMinor: 9 })];
  expect(sortWants(list, "cheapest").map((w) => w.id)).toEqual(["b", "c", "a"]);
  expect(sortWants(list, "priciest").map((w) => w.id)).toEqual(["c", "b", "a"]);
  expect(expenseFrom(want({ shop: "" }), [], "2027-01-01")).toMatchObject({ merchant: "Radar", notes: "", categoryId: null });
  expect(pictureUrl("http://img.cz/a.jpg")).toBe("https://img.cz/a.jpg");
});
