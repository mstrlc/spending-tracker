import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { renderWithProviders, stubApi } from "../test-utils";
import { AppLoginPage } from "./AppLoginPage";

const assign = vi.fn();
const me = () => Response.json({ id: "u1", email: "alice@example.com", displayName: "Alice" });

beforeEach(() => vi.stubGlobal("location", { ...window.location, assign, origin: window.location.origin }));

afterEach(() => {
  cleanup();
  assign.mockReset();
  vi.unstubAllGlobals();
});

test("hands the app a code only after asking", async () => {
  const fetchMock = stubApi({
    "GET /api/auth/me": me,
    "POST /api/auth/app-login": () => Response.json({ code: "c-1" }),
  });
  // A redirect in the link is ignored: the code only ever goes to the app.
  renderWithProviders(<AppLoginPage />, "/app-login?challenge=abc&state=s%261&redirect_uri=https%3A%2F%2Fevil.example");

  expect(await screen.findByText("alice@example.com")).toBeTruthy();
  expect(fetchMock.mock.calls.some(([r]) => r.method === "POST")).toBe(false);
  fireEvent.click(screen.getByRole("button", { name: "Log in to the app" }));

  await waitFor(() => expect(assign).toHaveBeenCalledWith("dev.spendingtracker.ios://login?code=c-1&state=s%261"));
  const post = fetchMock.mock.calls.map(([r]) => r).find((r) => r.method === "POST")!;
  expect(await post.json()).toEqual({ codeChallenge: "abc" });
});

test("cancelling goes back without a code", async () => {
  const fetchMock = stubApi({ "GET /api/auth/me": me });
  renderWithProviders(<AppLoginPage />, "/app-login?challenge=abc&state=s1");
  fireEvent.click(await screen.findByRole("button", { name: "Cancel" }));
  expect(assign).toHaveBeenCalledWith("dev.spendingtracker.ios://login?error=access_denied&state=s1");
  expect(fetchMock.mock.calls.some(([r]) => r.method === "POST")).toBe(false);
});

test("shows the server's reason and stays", async () => {
  stubApi({
    "GET /api/auth/me": me,
    "POST /api/auth/app-login": () =>
      Response.json({ code: "invalid_challenge", message: "The app must use PKCE with S256." }, { status: 400 }),
  });
  renderWithProviders(<AppLoginPage />, "/app-login?challenge=abc&state=s1");
  fireEvent.click(await screen.findByRole("button", { name: "Log in to the app" }));
  expect(await screen.findByText("The app must use PKCE with S256.")).toBeTruthy();
  expect(assign).not.toHaveBeenCalled();
});

test("an incomplete link offers nothing to approve", () => {
  stubApi({ "GET /api/auth/me": me });
  renderWithProviders(<AppLoginPage />, "/app-login?challenge=abc");
  expect(screen.getByText("Can't log in to the app")).toBeTruthy();
  expect(screen.queryByRole("button")).toBeNull();
});
