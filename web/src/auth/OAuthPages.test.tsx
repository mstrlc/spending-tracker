import { afterEach, expect, test, vi } from "vitest";
import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { renderWithProviders, stubApi } from "../test-utils";
import { OAuthAuthorizePage, authorizeRequestFrom } from "./OAuthPages";

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const query =
  "client_id=c1&redirect_uri=http%3A%2F%2Flocalhost%3A4242%2Fcallback&response_type=code" +
  "&code_challenge=abc&code_challenge_method=S256&state=s1&scope=read";

test("reads the authorization request from the query", () => {
  expect(authorizeRequestFrom(new URLSearchParams(query))).toEqual({
    clientId: "c1",
    redirectUri: "http://localhost:4242/callback",
    responseType: "code",
    codeChallenge: "abc",
    codeChallengeMethod: "S256",
    state: "s1",
    scope: "read",
    resource: null,
  });
  expect(authorizeRequestFrom(new URLSearchParams("client_id=c1"))).toBeNull();
});

test("asks before connecting and sends the browser back with the server's answer", async () => {
  const assign = vi.fn();
  vi.stubGlobal("location", { ...window.location, assign, origin: window.location.origin });
  const fetchMock = stubApi({
    "GET /api/auth/me": () => Response.json({ id: "u1", email: "alice@example.com", displayName: "Alice" }),
    "GET /api/oauth/authorize": () =>
      Response.json({ clientName: "Claude Code", redirectTo: "localhost:4242", approvedBefore: false, asksToSync: false }),
    "POST /api/oauth/authorize": () => Response.json({ redirectUrl: "http://localhost:4242/callback?code=x&state=s1" }),
  });
  renderWithProviders(<OAuthAuthorizePage />, `/oauth/authorize?${query}`);

  expect(await screen.findByText("Connect Claude Code?")).toBeTruthy();
  expect(screen.getByText("localhost:4242")).toBeTruthy();
  expect(screen.queryByRole("checkbox")).toBeNull();
  fireEvent.click(screen.getByRole("button", { name: "Allow read-only access" }));

  await waitFor(() => expect(assign).toHaveBeenCalledWith("http://localhost:4242/callback?code=x&state=s1"));
  const post = fetchMock.mock.calls.map(([r]) => r).find((r) => r.method === "POST")!;
  expect(await post.json()).toMatchObject({ approve: true, allowSync: false, request: { clientId: "c1", state: "s1" } });
});

test("bank syncs are only allowed when ticked", async () => {
  vi.stubGlobal("location", { ...window.location, assign: vi.fn(), origin: window.location.origin });
  const fetchMock = stubApi({
    "GET /api/auth/me": () => Response.json({ id: "u1", email: "alice@example.com", displayName: "Alice" }),
    "GET /api/oauth/authorize": () =>
      Response.json({ clientName: "Claude Code", redirectTo: "localhost:4242", approvedBefore: true, asksToSync: true }),
    "POST /api/oauth/authorize": () => Response.json({ redirectUrl: "http://localhost:4242/callback?code=x&state=s1" }),
  });
  renderWithProviders(<OAuthAuthorizePage />, `/oauth/authorize?${query}+sync`);

  const box = await screen.findByRole("checkbox", { name: /Also let it sync bank feeds/ });
  expect(box.getAttribute("aria-checked")).toBe("false");
  expect(screen.getByRole("button", { name: "Allow read-only access" })).toBeTruthy();
  fireEvent.click(box);
  fireEvent.click(screen.getByRole("button", { name: "Allow reading and bank syncs" }));

  await waitFor(() => expect(fetchMock.mock.calls.some(([r]) => r.method === "POST")).toBe(true));
  const post = fetchMock.mock.calls.map(([r]) => r).find((r) => r.method === "POST")!;
  expect(await post.json()).toMatchObject({ approve: true, allowSync: true });
});

test("shows the server's reason instead of redirecting a bad request", async () => {
  stubApi({
    "GET /api/auth/me": () => Response.json({ id: "u1", email: "alice@example.com", displayName: "Alice" }),
    "GET /api/oauth/authorize": () =>
      Response.json(
        { code: "invalid_redirect_uri", message: "This app asked to go back somewhere it didn't register." },
        { status: 400 },
      ),
  });
  renderWithProviders(<OAuthAuthorizePage />, `/oauth/authorize?${query}`);

  expect((await screen.findByRole("alert")).textContent).toBe("This app asked to go back somewhere it didn't register.");
  expect(screen.queryByRole("button", { name: "Allow read-only access" })).toBeNull();
});
