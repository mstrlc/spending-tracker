import { keepPreviousData, useInfiniteQuery, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "./client";
import { ApiFailure, unwrap } from "./errors";
import { todayIso } from "../lib/dates";
import type {
  AccountBalanceInput,
  AccountInput,
  ActivityEntity,
  BankFeedInput,
  BankRowRef,
  SplitDraft,
  CategoryInput,
  ContributionInput,
  FeeInput,
  FeedFromAccount,
  ExpenseInput,
  Household,
  HouseholdImport,
  HouseholdRole,
  HouseholdSettings,
  IncomeInput,
  InboxRuleInput,
  OAuthAuthorizeRequest,
  GoalInput,
  GoalLineInput,
  PlannedItemInput,
  RecurringPaymentInput,
  AssetInput,
  MerchantInput,
  OrderItemAssignment,
  SettlementInput,
  SplitRuleInput,
  TransferInput,
  TripInput,
  ValuationInput,
  WantInput,
} from "./types";

export type BankRowStatus = "pending" | "decided";

export const keys = {
  me: ["me"] as const,
  connectedApps: ["connected-apps"] as const,
  households: ["households"] as const,
  household: (id: string) => ["households", id] as const,
  members: (id: string) => ["households", id, "members"] as const,
  invites: (id: string) => ["households", id, "invites"] as const,
  invitePreview: (token: string) => ["invite", token] as const,
  accounts: (id: string) => ["households", id, "accounts"] as const,
  categories: (id: string) => ["households", id, "categories"] as const,
  expenses: (id: string, from?: string, to?: string) =>
    from === undefined ? (["households", id, "expenses"] as const) : (["households", id, "expenses", from, to] as const),
  income: (id: string, from?: string, to?: string) =>
    from === undefined ? (["households", id, "income"] as const) : (["households", id, "income", from, to] as const),
  transfers: (id: string, from?: string, to?: string, accountId?: string) =>
    from === undefined
      ? (["households", id, "transfers"] as const)
      : (["households", id, "transfers", from, to, accountId ?? ""] as const),
  assets: (id: string) => ["households", id, "assets"] as const,
  trips: (id: string) => ["households", id, "trips"] as const,
  recurring: (id: string) => ["households", id, "recurring"] as const,
  merchants: (id: string) => ["households", id, "merchants"] as const,
  contributions: (id: string, assetId: string) => ["households", id, "assets", assetId, "contributions"] as const,
  valuations: (id: string, assetId: string) => ["households", id, "assets", assetId, "valuations"] as const,
  fees: (id: string, assetId: string) => ["households", id, "assets", assetId, "fees"] as const,
  assetHistory: (id: string, assetId?: string) => ["households", id, "assets", "history", assetId ?? "all"] as const,
  assetSummary: (id: string) => ["households", id, "assets", "summary"] as const,
  // Under "assets" too: whatever moves a balance changes how much isn't assigned to a goal.
  goals: (id: string) => ["households", id, "assets", "goals"] as const,
  // Under the goals, whose plans are drawn on it.
  forecast: (id: string) => ["households", id, "assets", "goals", "forecast"] as const,
  // Under the forecast, which says when each fits.
  wants: (id: string) => ["households", id, "assets", "goals", "forecast", "wants"] as const,
  // Under "assets", so anything that refreshes the holdings refreshes the account values too.
  accountValues: (id: string) => ["households", id, "assets", "accounts"] as const,
  accountBalances: (id: string, accountId: string) => ["households", id, "assets", "accounts", accountId, "balances"] as const,
  securitySearch: (query: string) => ["securities", query] as const,
  activity: (id: string, entity?: ActivityEntity) => ["households", id, "activity", entity ?? "all"] as const,
  overview: (id: string, month: string, whose?: string) => ["households", id, "overview", month, whose ?? "all"] as const,
  splitRules: (id: string) => ["households", id, "split-rules"] as const,
  inboxRules: (id: string) => ["households", id, "inbox-rules"] as const,
  orders: (id: string) => ["households", id, "orders"] as const,
  orderMail: (id: string) => ["households", id, "order-mail"] as const,
  settings: (id: string) => ["households", id, "settings"] as const,
  bankConnections: (id: string) => ["households", id, "bank-connections"] as const,
  bankInstitutions: (id: string, country: string) => ["households", id, "bank-institutions", country] as const,
  bankFeeds: (id: string) => ["households", id, "bank-feeds"] as const,
  bankRows: (id: string, status?: BankRowStatus) =>
    status === undefined ? (["households", id, "bank-rows"] as const) : (["households", id, "bank-rows", status] as const),
  balances: (id: string, from?: string, to?: string) =>
    from === undefined ? (["households", id, "balances"] as const) : (["households", id, "balances", from, to] as const),
  imports: (id: string) => ["households", id, "imports"] as const,
};

// ---- Auth ----

/** The logged-in user, or null when there is no session. */
export function useMe() {
  return useQuery({
    queryKey: keys.me,
    queryFn: async () => {
      try {
        return unwrap(await api.GET("/api/auth/me"));
      } catch (e) {
        if (e instanceof ApiFailure && e.status === 401) return null;
        throw e;
      }
    },
    staleTime: Infinity,
  });
}

export function useLogin() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: { email: string; password: string }) =>
      unwrap(await api.POST("/api/auth/login", { body })),
    onSuccess: (me) => {
      qc.clear();
      qc.setQueryData(keys.me, me);
    },
  });
}

export function useSignup() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: { email: string; password: string; displayName: string }) =>
      unwrap(await api.POST("/api/auth/signup", { body })),
    onSuccess: (me) => {
      qc.clear();
      qc.setQueryData(keys.me, me);
    },
  });
}

export function useLogout() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async () => {
      await api.POST("/api/auth/logout");
    },
    onSuccess: () => {
      qc.clear();
      qc.setQueryData(keys.me, null);
    },
  });
}

/** Changes the signed-in user's password; their other sessions end, this one stays. */
export function useChangePassword() {
  return useMutation({
    mutationFn: async (body: { currentPassword: string; newPassword: string }) =>
      unwrap(await api.POST("/api/auth/password", { body })),
  });
}

// ---- Connected apps (OAuth) ----

/** Checks an app's authorization request for the consent page: who is asking, and where it sends you back. */
export function useOAuthConsent(request: OAuthAuthorizeRequest | null) {
  return useQuery({
    queryKey: ["oauth-consent", request],
    enabled: request !== null,
    retry: false,
    queryFn: async () =>
      unwrap(
        await api.GET("/api/oauth/authorize", {
          params: {
            query: {
              client_id: request!.clientId,
              redirect_uri: request!.redirectUri,
              response_type: request!.responseType,
              code_challenge: request!.codeChallenge,
              code_challenge_method: request!.codeChallengeMethod,
              state: request!.state ?? undefined,
              scope: request!.scope ?? undefined,
              resource: request!.resource ?? undefined,
            },
          },
        }),
      ),
  });
}

/** Logs a mobile app in as you: the code for the app that opened the page with this challenge. */
export function useApproveAppLogin() {
  return useMutation({
    mutationFn: async (codeChallenge: string) => unwrap(await api.POST("/api/auth/app-login", { body: { codeChallenge } })),
  });
}

export function useOAuthDecision() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: { request: OAuthAuthorizeRequest; approve: boolean; allowSync: boolean }) =>
      unwrap(await api.POST("/api/oauth/authorize", { body })),
    onSuccess: () => qc.invalidateQueries({ queryKey: keys.connectedApps }),
  });
}

export function useConnectedApps() {
  return useQuery({
    queryKey: keys.connectedApps,
    queryFn: async () => unwrap(await api.GET("/api/oauth/grants")),
  });
}

export function useDisconnectApp() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (grantId: string) =>
      unwrap(await api.DELETE("/api/oauth/grants/{grantId}", { params: { path: { grantId } } })),
    onSuccess: () => qc.invalidateQueries({ queryKey: keys.connectedApps }),
  });
}

// ---- Households ----

export function useHouseholds() {
  return useQuery({
    queryKey: keys.households,
    queryFn: async () => unwrap(await api.GET("/api/households")),
  });
}

export function useCreateHousehold() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: { name: string; currency: string }) =>
      unwrap(await api.POST("/api/households", { body })),
    onSuccess: (household) => {
      // Callers navigate to the new household right away; the cached list must already contain it,
      // because invalidation alone doesn't refetch a query nothing on screen is watching.
      qc.setQueryData<Household[]>(keys.households, (old) => [...(old ?? []), household]);
      return qc.invalidateQueries({ queryKey: keys.households });
    },
  });
}

export function useMembers(householdId: string) {
  return useQuery({
    queryKey: keys.members(householdId),
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/members", { params: { path: { householdId } } })),
  });
}

/** Adds a member without a login: someone things can belong to, who can't sign in. */
export function useAddMember(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (displayName: string) =>
      unwrap(
        await api.POST("/api/households/{householdId}/members", { params: { path: { householdId } }, body: { displayName } }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.members(householdId) }),
  });
}

export function useUpdateMember(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ userId, displayName, legalName }: { userId: string; displayName: string; legalName?: string | null }) =>
      unwrap(
        await api.PUT("/api/households/{householdId}/members/{userId}", {
          params: { path: { householdId, userId } },
          body: { displayName, legalName },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.members(householdId) }),
  });
}

/** An owner sets a member's password, signing them out everywhere. */
export function useSetMemberPassword(householdId: string) {
  return useMutation({
    mutationFn: async ({ userId, newPassword }: { userId: string; newPassword: string }) =>
      unwrap(
        await api.PUT("/api/households/{householdId}/members/{userId}/password", {
          params: { path: { householdId, userId } },
          body: { newPassword },
        }),
      ),
  });
}

/** Removes a member; with leaving, the current user leaves and the household drops out of their list. */
export function useRemoveMember(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ userId }: { userId: string; leaving: boolean }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/members/{userId}", {
          params: { path: { householdId, userId } },
        }),
      ),
    onSuccess: (_, { leaving }) => {
      if (!leaving) return qc.invalidateQueries({ queryKey: keys.members(householdId) });
      qc.setQueryData<Household[]>(keys.households, (old) => old?.filter((h) => h.id !== householdId));
      qc.removeQueries({ queryKey: keys.household(householdId) });
    },
  });
}

// ---- Invites ----

export function useInvites(householdId: string, enabled = true) {
  return useQuery({
    queryKey: keys.invites(householdId),
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/invites", { params: { path: { householdId } } })),
    enabled,
  });
}

export function useCreateInvite(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: { email: string; role: HouseholdRole; claimUserId?: string | null }) =>
      unwrap(await api.POST("/api/households/{householdId}/invites", { params: { path: { householdId } }, body })),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.invites(householdId) }),
  });
}

export function useRevokeInvite(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (inviteId: string) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/invites/{inviteId}", {
          params: { path: { householdId, inviteId } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.invites(householdId) }),
  });
}

/** What an invite link points at. Works without a session. */
export function useInvitePreview(token: string) {
  return useQuery({
    queryKey: keys.invitePreview(token),
    queryFn: async () => unwrap(await api.GET("/api/invites/{token}", { params: { path: { token } } })),
    retry: false,
  });
}

export function useAcceptInvite(token: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async () => unwrap(await api.POST("/api/invites/{token}/accept", { params: { path: { token } } })),
    onSuccess: (household) => {
      // As with creating a household: the caller navigates straight to it, so the list must contain it now.
      qc.setQueryData<Household[]>(keys.households, (old) => [...(old ?? []).filter((h) => h.id !== household.id), household]);
      return qc.invalidateQueries({ queryKey: keys.households });
    },
  });
}

// ---- Accounts ----

export function useAccounts(householdId: string) {
  return useQuery({
    queryKey: keys.accounts(householdId),
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/accounts", { params: { path: { householdId } } })),
  });
}

export function useSaveAccount(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: AccountInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/accounts", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/accounts/{accountId}", {
              params: { path: { householdId, accountId: id } },
              body: input,
            }),
          ),
    onSettled: () => {
      qc.invalidateQueries({ queryKey: keys.accounts(householdId) });
      // Whose an account is decides who paid.
      qc.invalidateQueries({ queryKey: keys.balances(householdId) });
      qc.invalidateQueries({ queryKey: keys.expenses(householdId) });
    },
  });
}

export function useDeleteAccount(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/accounts/{accountId}", {
          params: { path: { householdId, accountId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.accounts(householdId) }),
  });
}

// ---- Debts ----

export function useBalances(householdId: string, from: string, to: string) {
  return useQuery({
    queryKey: keys.balances(householdId, from, to),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/balances", {
          params: { path: { householdId }, query: { from, to } },
        }),
      ),
  });
}

export function useSplitRules(householdId: string) {
  return useQuery({
    queryKey: keys.splitRules(householdId),
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/split-rules", { params: { path: { householdId } } })),
  });
}

/** A rule changes who owes what on every expense it covers. */
function invalidateSplits(qc: ReturnType<typeof useQueryClient>, householdId: string) {
  qc.invalidateQueries({ queryKey: keys.splitRules(householdId) });
  qc.invalidateQueries({ queryKey: keys.balances(householdId) });
  qc.invalidateQueries({ queryKey: keys.expenses(householdId) });
}

export function useSaveSplitRule(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: SplitRuleInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/split-rules", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/split-rules/{ruleId}", {
              params: { path: { householdId, ruleId: id } },
              body: input,
            }),
          ),
    onSettled: () => invalidateSplits(qc, householdId),
  });
}

export function useDeleteSplitRule(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/split-rules/{ruleId}", {
          params: { path: { householdId, ruleId: id }, query: { version } },
        }),
      ),
    onSettled: () => invalidateSplits(qc, householdId),
  });
}

export function useSettlements(householdId: string, from: string, to: string) {
  return useQuery({
    queryKey: [...keys.balances(householdId), "settlements", from, to],
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/settlements", {
          params: { path: { householdId }, query: { from, to } },
        }),
      ),
  });
}

export function useSaveSettlement(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: SettlementInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/settlements", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/settlements/{settlementId}", {
              params: { path: { householdId, settlementId: id } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.balances(householdId) }),
  });
}

export function useDeleteSettlement(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/settlements/{settlementId}", {
          params: { path: { householdId, settlementId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.balances(householdId) }),
  });
}

// ---- Transfers ----

export function useTransfers(householdId: string, from: string, to: string, accountId?: string) {
  return useQuery({
    queryKey: keys.transfers(householdId, from, to, accountId),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/transfers", {
          params: { path: { householdId }, query: { from, to, ...(accountId ? { accountId } : {}) } },
        }),
      ),
  });
}

export function useSaveTransfer(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: TransferInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/transfers", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/transfers/{transferId}", {
              params: { path: { householdId, transferId: id } },
              body: input,
            }),
          ),
    onSettled: () => {
      qc.invalidateQueries({ queryKey: keys.transfers(householdId) });
      qc.invalidateQueries({ queryKey: keys.balances(householdId) });
      qc.invalidateQueries({ queryKey: keys.assets(householdId) });
      qc.invalidateQueries({ queryKey: ["households", householdId, "activity"] });
    },
  });
}

export function useDeleteTransfer(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/transfers/{transferId}", {
          params: { path: { householdId, transferId: id }, query: { version } },
        }),
      ),
    onSettled: () => {
      qc.invalidateQueries({ queryKey: keys.transfers(householdId) });
      qc.invalidateQueries({ queryKey: keys.balances(householdId) });
      qc.invalidateQueries({ queryKey: keys.assets(householdId) });
      qc.invalidateQueries({ queryKey: keys.bankRows(householdId) });
      qc.invalidateQueries({ queryKey: keys.bankFeeds(householdId) });
      qc.invalidateQueries({ queryKey: ["households", householdId, "activity"] });
    },
  });
}

// ---- Trips ----

export function useTrips(householdId: string) {
  return useQuery({
    queryKey: keys.trips(householdId),
    queryFn: async () => unwrap(await api.GET("/api/households/{householdId}/trips", { params: { path: { householdId } } })),
  });
}

export function useSaveTrip(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: TripInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/trips", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/trips/{tripId}", {
              params: { path: { householdId, tripId: id } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.trips(householdId) }),
  });
}

export function useDeleteTrip(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/trips/{tripId}", {
          params: { path: { householdId, tripId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.trips(householdId) }),
  });
}

// ---- Recurring payments ----

/** Recurring payments as they stand on [today], and merchants that look recurring. */
export function useRecurring(householdId: string, today: string) {
  return useQuery({
    queryKey: [...keys.recurring(householdId), today],
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/recurring", { params: { path: { householdId }, query: { today } } })),
  });
}

export function useSaveRecurring(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: RecurringPaymentInput }) =>
      id === undefined
        ? unwrap(
            await api.POST("/api/households/{householdId}/recurring", {
              params: { path: { householdId }, query: { today: todayIso() } },
              body: input,
            }),
          )
        : unwrap(
            await api.PUT("/api/households/{householdId}/recurring/{recurringId}", {
              params: { path: { householdId, recurringId: id }, query: { today: todayIso() } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.recurring(householdId) }),
  });
}

export function useDeleteRecurring(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/recurring/{recurringId}", {
          params: { path: { householdId, recurringId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.recurring(householdId) }),
  });
}

// ---- Goals ----

/** The goals as they stand on [today], and how much money at hand is assigned to them. */
export function useGoals(householdId: string, today: string) {
  return useQuery({
    queryKey: [...keys.goals(householdId), today],
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/goals", { params: { path: { householdId }, query: { today } } })),
  });
}

export function useSaveGoal(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: GoalInput }) =>
      id === undefined
        ? unwrap(
            await api.POST("/api/households/{householdId}/goals", {
              params: { path: { householdId }, query: { today: todayIso() } },
              body: input,
            }),
          )
        : unwrap(
            await api.PUT("/api/households/{householdId}/goals/{goalId}", {
              params: { path: { householdId, goalId: id }, query: { today: todayIso() } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.goals(householdId) }),
  });
}

export function useDeleteGoal(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/goals/{goalId}", {
          params: { path: { householdId, goalId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.goals(householdId) }),
  });
}

export function useSaveGoalLine(householdId: string, goalId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: GoalLineInput }) =>
      id === undefined
        ? unwrap(
            await api.POST("/api/households/{householdId}/goals/{goalId}/lines", {
              params: { path: { householdId, goalId } },
              body: input,
            }),
          )
        : unwrap(
            await api.PUT("/api/households/{householdId}/goals/{goalId}/lines/{lineId}", {
              params: { path: { householdId, goalId, lineId: id } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.goals(householdId) }),
  });
}

export function useDeleteGoalLine(householdId: string, goalId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/goals/{goalId}/lines/{lineId}", {
          params: { path: { householdId, goalId, lineId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.goals(householdId) }),
  });
}

/** Says which budget line an expense pays for; null takes it off. */
export function useSetGoalExpense(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ expenseId, lineId }: { expenseId: string; lineId: string | null }) =>
      unwrap(
        await api.PUT("/api/households/{householdId}/goal-expenses/{expenseId}", {
          params: { path: { householdId, expenseId } },
          body: { lineId },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.goals(householdId) }),
  });
}

// ---- Forecast ----

/** Money at hand by month's end for the running month and [months] more, as of [today]. */
export function useForecast(householdId: string, today: string, months: number) {
  return useQuery({
    queryKey: [...keys.forecast(householdId), today, months],
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/forecast", { params: { path: { householdId }, query: { today, months } } })),
    // The chart stays while a longer range loads.
    placeholderData: keepPreviousData,
  });
}

export function useSavePlannedItem(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: PlannedItemInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/planned-items", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/planned-items/{itemId}", {
              params: { path: { householdId, itemId: id } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.forecast(householdId) }),
  });
}

export function useDeletePlannedItem(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/planned-items/{itemId}", {
          params: { path: { householdId, itemId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.forecast(householdId) }),
  });
}

// ---- Wants ----

/** What the household would like to buy, and when each fits, as of [today]. */
export function useWants(householdId: string, today: string) {
  return useQuery({
    queryKey: [...keys.wants(householdId), today],
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/wants", { params: { path: { householdId }, query: { today } } })),
  });
}

export function useSaveWant(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: WantInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/wants", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/wants/{wantId}", {
              params: { path: { householdId, wantId: id } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.wants(householdId) }),
  });
}

export function useDeleteWant(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/wants/{wantId}", {
          params: { path: { householdId, wantId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.wants(householdId) }),
  });
}

/** Reads a product's page for a want's details; saves nothing. */
export function usePreviewWant(householdId: string) {
  return useMutation({
    mutationFn: async (url: string) =>
      unwrap(await api.POST("/api/households/{householdId}/wants/preview", { params: { path: { householdId } }, body: { url } })),
  });
}

// ---- Merchants ----

export function useMerchants(householdId: string) {
  return useQuery({
    queryKey: keys.merchants(householdId),
    queryFn: async () => unwrap(await api.GET("/api/households/{householdId}/merchants", { params: { path: { householdId } } })),
  });
}

/** Merchant names show on expenses, the overview and the activity log, so a change refreshes the whole household. */
function useInvalidateHousehold(householdId: string) {
  const qc = useQueryClient();
  return () => qc.invalidateQueries({ queryKey: keys.household(householdId) });
}

export function useSaveMerchant(householdId: string) {
  const invalidate = useInvalidateHousehold(householdId);
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: MerchantInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/merchants", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/merchants/{merchantId}", {
              params: { path: { householdId, merchantId: id } },
              body: input,
            }),
          ),
    onSettled: invalidate,
  });
}

export function useMergeMerchant(householdId: string) {
  const invalidate = useInvalidateHousehold(householdId);
  return useMutation({
    mutationFn: async ({ id, version, intoId }: { id: string; version: number; intoId: string }) =>
      unwrap(
        await api.POST("/api/households/{householdId}/merchants/{merchantId}/merge", {
          params: { path: { householdId, merchantId: id } },
          body: { intoId, version },
        }),
      ),
    onSettled: invalidate,
  });
}

export function useDeleteMerchant(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/merchants/{merchantId}", {
          params: { path: { householdId, merchantId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.merchants(householdId) }),
  });
}

// ---- Categories ----

export function useCategories(householdId: string) {
  return useQuery({
    queryKey: keys.categories(householdId),
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/categories", { params: { path: { householdId } } })),
  });
}

export function useSaveCategory(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: CategoryInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/categories", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/categories/{categoryId}", {
              params: { path: { householdId, categoryId: id } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.categories(householdId) }),
  });
}

export function useDeleteCategory(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/categories/{categoryId}", {
          params: { path: { householdId, categoryId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.categories(householdId) }),
  });
}

// ---- Expenses ----

export function useExpenses(householdId: string, from: string, to: string) {
  return useQuery({
    queryKey: keys.expenses(householdId, from, to),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/expenses", {
          params: { path: { householdId }, query: { from, to } },
        }),
      ),
  });
}

export type SpendingReportQuery = {
  from?: string;
  to?: string;
  categoryId?: string;
  /** Categories to leave out, with their subcategories. */
  excludeCategoryId?: string[];
  merchantId?: string;
  accountId?: string;
  whose?: string;
};

/** Spending over any period and filter (`/spending-report`). Under the expenses key, so saving an expense refreshes it. */
export function useSpendingReport(householdId: string, query: SpendingReportQuery, today: string) {
  return useQuery({
    queryKey: [...keys.expenses(householdId), "report", query, today] as const,
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/spending-report", {
          params: { path: { householdId }, query: { ...query, today } },
        }),
      ),
    placeholderData: (previous) => previous,
  });
}

/** The expenses at one merchant, newest first (what a refund picks its original from); idle without a merchant. */
export function useMerchantExpenses(householdId: string, merchantId: string | undefined) {
  return useQuery({
    queryKey: [...keys.expenses(householdId), "merchant", merchantId] as const,
    enabled: merchantId !== undefined,
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/expenses", {
          params: { path: { householdId }, query: { merchantId } },
        }),
      ),
  });
}

export function useSaveExpense(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: ExpenseInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/expenses", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/expenses/{expenseId}", {
              params: { path: { householdId, expenseId: id } },
              body: input,
            }),
          ),
    onSettled: () => {
      qc.invalidateQueries({ queryKey: keys.expenses(householdId) });
      qc.invalidateQueries({ queryKey: keys.balances(householdId) });
      // It may have added a merchant, and moves the totals of the others.
      qc.invalidateQueries({ queryKey: keys.merchants(householdId) });
      invalidateInbox(qc, householdId);
    },
  });
}

export function useDeleteExpense(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/expenses/{expenseId}", {
          params: { path: { householdId, expenseId: id }, query: { version } },
        }),
      ),
    onSettled: () =>
      Promise.all([
        qc.invalidateQueries({ queryKey: keys.expenses(householdId) }),
        qc.invalidateQueries({ queryKey: keys.balances(householdId) }),
        // Its bank rows go back to the inbox.
        invalidateInbox(qc, householdId),
      ]),
  });
}

// ---- Income ----

export function useIncome(householdId: string, from: string, to: string) {
  return useQuery({
    queryKey: keys.income(householdId, from, to),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/income", {
          params: { path: { householdId }, query: { from, to } },
        }),
      ),
  });
}

export function useSaveIncome(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: IncomeInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/income", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/income/{incomeId}", {
              params: { path: { householdId, incomeId: id } },
              body: input,
            }),
          ),
    onSettled: () =>
      Promise.all([
        qc.invalidateQueries({ queryKey: keys.income(householdId) }),
        invalidateInbox(qc, householdId),
      ]),
  });
}

export function useDeleteIncome(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/income/{incomeId}", {
          params: { path: { householdId, incomeId: id }, query: { version } },
        }),
      ),
    onSettled: () =>
      Promise.all([
        qc.invalidateQueries({ queryKey: keys.income(householdId) }),
        invalidateInbox(qc, householdId),
      ]),
  });
}

// ---- Assets ----
// Contributions and valuations change a holding's figures, so saving one refetches the holdings too.

export function useAssets(householdId: string) {
  return useQuery({
    queryKey: keys.assets(householdId),
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/assets", { params: { path: { householdId } } })),
  });
}

export function useSaveAsset(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: AssetInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/assets", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/assets/{assetId}", {
              params: { path: { householdId, assetId: id } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.assets(householdId) }),
  });
}

export function useDeleteAsset(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/assets/{assetId}", {
          params: { path: { householdId, assetId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.assets(householdId) }),
  });
}

export function useAssetSummary(householdId: string) {
  return useQuery({
    queryKey: keys.assetSummary(householdId),
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/assets/summary", { params: { path: { householdId } } })),
  });
}

/** Put in and worth at each month end, then today: all holdings, or only [assetId]. */
/** Every account's value today: read from the bank or worked out from a balance check. */
export function useAccountValues(householdId: string) {
  return useQuery({
    queryKey: keys.accountValues(householdId),
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/assets/accounts", { params: { path: { householdId } } })),
  });
}

export function useAccountBalances(householdId: string, accountId: string) {
  return useQuery({
    queryKey: keys.accountBalances(householdId, accountId),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/accounts/{accountId}/balances", {
          params: { path: { householdId, accountId } },
        }),
      ),
  });
}

// A balance check moves net worth, so the holdings' totals and the overview refetch too.
function invalidateBalanceChecks(qc: ReturnType<typeof useQueryClient>, householdId: string) {
  qc.invalidateQueries({ queryKey: keys.assets(householdId) });
  qc.invalidateQueries({ queryKey: ["households", householdId, "overview"] });
}

export function useAddAccountBalance(householdId: string, accountId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (input: AccountBalanceInput) =>
      unwrap(
        await api.POST("/api/households/{householdId}/accounts/{accountId}/balances", {
          params: { path: { householdId, accountId } },
          body: input,
        }),
      ),
    onSettled: () => invalidateBalanceChecks(qc, householdId),
  });
}

export function useDeleteAccountBalance(householdId: string, accountId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/accounts/{accountId}/balances/{balanceId}", {
          params: { path: { householdId, accountId, balanceId: id }, query: { version } },
        }),
      ),
    onSettled: () => invalidateBalanceChecks(qc, householdId),
  });
}

export function useAssetHistory(householdId: string, assetId?: string) {
  return useQuery({
    queryKey: keys.assetHistory(householdId, assetId),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/assets/history", {
          params: { path: { householdId }, query: { assetId } },
        }),
      ),
  });
}

/** Securities matching [query]; idle until it has two characters. */
export function useSecuritySearch(query: string) {
  return useQuery({
    queryKey: keys.securitySearch(query),
    queryFn: async () => unwrap(await api.GET("/api/securities/search", { params: { query: { q: query } } })),
    enabled: query.length >= 2,
    staleTime: 5 * 60_000,
  });
}

/** ČNB exchange rate for 1 unit of [from] in [to] on or before [date]. */
export function useFxRate(from: string | undefined, to: string, date: string) {
  return useQuery({
    queryKey: ["fx", from, to, date] as const,
    queryFn: async () =>
      unwrap(await api.GET("/api/securities/fx", { params: { query: { from: from ?? to, to, date } } })),
    enabled: Boolean(from && from !== to && date),
    staleTime: 60 * 60_000,
  });
}

export function useContributions(householdId: string, assetId: string) {
  return useQuery({
    queryKey: keys.contributions(householdId, assetId),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/assets/{assetId}/contributions", {
          params: { path: { householdId, assetId } },
        }),
      ),
  });
}

export function useSaveContribution(householdId: string, assetId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: ContributionInput }) =>
      id === undefined
        ? unwrap(
            await api.POST("/api/households/{householdId}/assets/{assetId}/contributions", {
              params: { path: { householdId, assetId } },
              body: input,
            }),
          )
        : unwrap(
            await api.PUT("/api/households/{householdId}/assets/{assetId}/contributions/{contributionId}", {
              params: { path: { householdId, assetId, contributionId: id } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.assets(householdId) }),
  });
}

export function useDeleteContribution(householdId: string, assetId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/assets/{assetId}/contributions/{contributionId}", {
          params: { path: { householdId, assetId, contributionId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.assets(householdId) }),
  });
}

export function useValuations(householdId: string, assetId: string) {
  return useQuery({
    queryKey: keys.valuations(householdId, assetId),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/assets/{assetId}/valuations", {
          params: { path: { householdId, assetId } },
        }),
      ),
  });
}

export function useSaveValuation(householdId: string, assetId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: ValuationInput }) =>
      id === undefined
        ? unwrap(
            await api.POST("/api/households/{householdId}/assets/{assetId}/valuations", {
              params: { path: { householdId, assetId } },
              body: input,
            }),
          )
        : unwrap(
            await api.PUT("/api/households/{householdId}/assets/{assetId}/valuations/{valuationId}", {
              params: { path: { householdId, assetId, valuationId: id } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.assets(householdId) }),
  });
}

export function useDeleteValuation(householdId: string, assetId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/assets/{assetId}/valuations/{valuationId}", {
          params: { path: { householdId, assetId, valuationId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.assets(householdId) }),
  });
}

export function useFees(householdId: string, assetId: string) {
  return useQuery({
    queryKey: keys.fees(householdId, assetId),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/assets/{assetId}/fees", {
          params: { path: { householdId, assetId } },
        }),
      ),
  });
}

export function useSaveFee(householdId: string, assetId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: FeeInput }) =>
      id === undefined
        ? unwrap(
            await api.POST("/api/households/{householdId}/assets/{assetId}/fees", {
              params: { path: { householdId, assetId } },
              body: input,
            }),
          )
        : unwrap(
            await api.PUT("/api/households/{householdId}/assets/{assetId}/fees/{feeId}", {
              params: { path: { householdId, assetId, feeId: id } },
              body: input,
            }),
          ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.assets(householdId) }),
  });
}

export function useDeleteFee(householdId: string, assetId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/assets/{assetId}/fees/{feeId}", {
          params: { path: { householdId, assetId, feeId: id }, query: { version } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.assets(householdId) }),
  });
}

// ---- Activity and overview ----
// Both are read-only views over everything else, so mutations don't invalidate them; they refetch on every visit.

/** The household's audit log, newest first, a page at a time. */
export function useActivity(householdId: string, entity?: ActivityEntity) {
  return useInfiniteQuery({
    queryKey: keys.activity(householdId, entity),
    queryFn: async ({ pageParam }) =>
      unwrap(
        await api.GET("/api/households/{householdId}/activity", {
          params: { path: { householdId }, query: { entity, before: pageParam } },
        }),
      ),
    initialPageParam: undefined as number | undefined,
    getNextPageParam: (page) => page.nextBefore ?? undefined,
  });
}

/** [whose]: "joint" or a member's user id; undefined for the whole household. */
export function useOverview(householdId: string, month: string, today: string, whose?: string) {
  return useQuery({
    queryKey: keys.overview(householdId, month, whose),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/overview", {
          params: { path: { householdId }, query: { month, today, whose } },
        }),
      ),
  });
}

// ---- Import ----

/** Imports a file; with dryRun, only reports what it would create. A real import refreshes everything. */
export function useImport(householdId: string) {
  const qc = useQueryClient();
  const invalidate = useInvalidateHousehold(householdId);
  return useMutation({
    mutationFn: async ({ file, dryRun }: { file: HouseholdImport; dryRun: boolean }) =>
      unwrap(
        await api.POST("/api/households/{householdId}/import", {
          params: { path: { householdId }, query: { dryRun } },
          body: file,
        }),
      ),
    onSuccess: (result) => {
      if (!result.dryRun) {
        invalidate();
        qc.invalidateQueries({ queryKey: keys.households });
      }
    },
  });
}

export function useImports(householdId: string) {
  return useQuery({
    queryKey: keys.imports(householdId),
    queryFn: async () => unwrap(await api.GET("/api/households/{householdId}/imports", { params: { path: { householdId } } })),
  });
}

/** Undoes an import; with dryRun, only reports what it would remove, keep and unlink. */
export function useUndoImport(householdId: string) {
  const invalidate = useInvalidateHousehold(householdId);
  return useMutation({
    mutationFn: async ({ importId, dryRun }: { importId: string; dryRun: boolean }) =>
      unwrap(
        await api.POST("/api/households/{householdId}/imports/{id}/undo", {
          params: { path: { householdId, id: importId }, query: { dryRun } },
        }),
      ),
    onSuccess: (result) => {
      if (!result.dryRun) invalidate();
    },
  });
}

// ---- Inbox ----

function invalidateInbox(qc: ReturnType<typeof useQueryClient>, householdId: string) {
  qc.invalidateQueries({ queryKey: keys.bankRows(householdId) });
  qc.invalidateQueries({ queryKey: keys.bankFeeds(householdId) });
  qc.invalidateQueries({ queryKey: keys.bankConnections(householdId) });
  // Rules count the rows they filed.
  qc.invalidateQueries({ queryKey: keys.inboxRules(householdId) });
  // Orders list the pending rows they could be.
  qc.invalidateQueries({ queryKey: keys.orders(householdId) });
  qc.invalidateQueries({ queryKey: keys.orderMail(householdId) });
}

export function useBankConnections(householdId: string) {
  return useQuery({
    queryKey: keys.bankConnections(householdId),
    queryFn: async () => unwrap(await api.GET("/api/households/{householdId}/bank-connections", { params: { path: { householdId } } })),
  });
}

export function useBankInstitutions(householdId: string, country: string, enabled = true) {
  return useQuery({
    queryKey: keys.bankInstitutions(householdId, country),
    enabled,
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/bank-institutions", {
          params: { path: { householdId }, query: { country } },
        }),
      ),
  });
}

export function useStartBankConnection(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (institutionId: string) =>
      unwrap(
        await api.POST("/api/households/{householdId}/bank-connections", {
          params: { path: { householdId } },
          body: { institutionId },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.bankConnections(householdId) }),
  });
}

export function useFinishBankConnection(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (connectionId: string) =>
      unwrap(
        await api.POST("/api/households/{householdId}/bank-connections/{connectionId}/finish", {
          params: { path: { householdId, connectionId } },
        }),
      ),
    onSettled: () => qc.invalidateQueries({ queryKey: keys.bankConnections(householdId) }),
  });
}

export function useCreateConnectionFeeds(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ connectionId, feeds }: { connectionId: string; feeds: FeedFromAccount[] }) =>
      unwrap(
        await api.POST("/api/households/{householdId}/bank-connections/{connectionId}/feeds", {
          params: { path: { householdId, connectionId } },
          body: { feeds },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useSyncBankConnection(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (connectionId: string) =>
      unwrap(
        await api.POST("/api/households/{householdId}/bank-connections/{connectionId}/sync", {
          params: { path: { householdId, connectionId } },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useSyncAllBanks(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async () =>
      unwrap(
        await api.POST("/api/households/{householdId}/bank-connections/sync", {
          params: { path: { householdId } },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useSyncBankFeed(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (feedId: string) =>
      unwrap(
        await api.POST("/api/households/{householdId}/bank-feeds/{feedId}/sync", {
          params: { path: { householdId, feedId } },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useDeleteBankConnection(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/bank-connections/{connectionId}", {
          params: { path: { householdId, connectionId: id }, query: { version } },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useBankFeeds(householdId: string) {
  return useQuery({
    queryKey: keys.bankFeeds(householdId),
    queryFn: async () => unwrap(await api.GET("/api/households/{householdId}/bank-feeds", { params: { path: { householdId } } })),
  });
}

export function useSaveBankFeed(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: BankFeedInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/bank-feeds", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/bank-feeds/{feedId}", {
              params: { path: { householdId, feedId: id } },
              body: input,
            }),
          ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useDeleteBankFeed(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/bank-feeds/{feedId}", {
          params: { path: { householdId, feedId: id }, query: { version } },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useUploadStatement(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ feedId, content, fileName }: { feedId: string; content: string; fileName: string }) =>
      unwrap(
        await api.POST("/api/households/{householdId}/bank-feeds/{feedId}/statements", {
          params: { path: { householdId, feedId } },
          body: { content, fileName },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useBankRows(householdId: string, status: BankRowStatus) {
  return useQuery({
    queryKey: keys.bankRows(householdId, status),
    queryFn: async () =>
      unwrap(
        await api.GET("/api/households/{householdId}/bank-rows", {
          params: { path: { householdId }, query: { status } },
        }),
      ),
  });
}

/** Files rows under an existing expense or income line, skips them, or puts them back. */
export function useDecideBankRows(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (
      decision:
        | { action: "link"; rows: BankRowRef[]; expenseId?: string; incomeId?: string }
        | { action: "skip"; rows: BankRowRef[]; reason: string }
        | { action: "transfer"; rows: BankRowRef[]; otherAccountId?: string | null; notes?: string }
        | { action: "settle"; rows: BankRowRef[]; fromUserId: string; toUserId: string; notes?: string }
        | { action: "contribute"; rows: BankRowRef[]; assetId: string; notes?: string }
        | { action: "remember"; rows: BankRowRef[]; remember: boolean }
        | { action: "draft"; row: BankRowRef; draft: SplitDraft | null }
        | { action: "undo"; rows: BankRowRef[] },
    ) => {
      const path = { householdId };
      switch (decision.action) {
        case "link":
          return unwrap(
            await api.POST("/api/households/{householdId}/bank-rows/link", {
              params: { path },
              body: { rows: decision.rows, expenseId: decision.expenseId, incomeId: decision.incomeId },
            }),
          );
        case "skip":
          return unwrap(
            await api.POST("/api/households/{householdId}/bank-rows/skip", {
              params: { path },
              body: { rows: decision.rows, reason: decision.reason },
            }),
          );
        case "transfer":
          return unwrap(
            await api.POST("/api/households/{householdId}/bank-rows/transfer", {
              params: { path },
              body: { rows: decision.rows, otherAccountId: decision.otherAccountId ?? null, notes: decision.notes ?? "" },
            }),
          );
        case "settle":
          return unwrap(
            await api.POST("/api/households/{householdId}/bank-rows/settle", {
              params: { path },
              body: { rows: decision.rows, fromUserId: decision.fromUserId, toUserId: decision.toUserId, notes: decision.notes ?? "" },
            }),
          );
        case "contribute":
          return unwrap(
            await api.POST("/api/households/{householdId}/bank-rows/contribute", {
              params: { path },
              body: { rows: decision.rows, assetId: decision.assetId, notes: decision.notes ?? "" },
            }),
          );
        case "remember":
          return unwrap(
            await api.POST("/api/households/{householdId}/bank-rows/remember", {
              params: { path },
              body: { rows: decision.rows, remember: decision.remember },
            }),
          );
        case "draft":
          return [
            unwrap(
              await api.POST("/api/households/{householdId}/bank-rows/draft", {
                params: { path },
                body: { row: decision.row, draft: decision.draft },
              }),
            ),
          ];
        case "undo":
          return unwrap(await api.POST("/api/households/{householdId}/bank-rows/undo", { params: { path }, body: { rows: decision.rows } }));
      }
    },
    onSettled: (_data, _error, decision) => {
      invalidateInbox(qc, householdId);
      // Undoing a row made into a record deletes the record.
      if (decision.action === "undo") {
        qc.invalidateQueries({ queryKey: keys.expenses(householdId) });
        qc.invalidateQueries({ queryKey: keys.income(householdId) });
      }
      // Transfers change the joint contributions and liability entries, settlements the balance, and undo may delete either.
      // Contributions change what an asset is worth and what went in.
      if (decision.action === "undo" || decision.action === "transfer" || decision.action === "settle" || decision.action === "contribute") {
        qc.invalidateQueries({ queryKey: keys.balances(householdId) });
        qc.invalidateQueries({ queryKey: keys.transfers(householdId) });
        qc.invalidateQueries({ queryKey: keys.assets(householdId) });
      }
    },
  });
}

// ---- Inbox rules ----

export function useInboxRules(householdId: string) {
  return useQuery({
    queryKey: keys.inboxRules(householdId),
    queryFn: async () => unwrap(await api.GET("/api/households/{householdId}/inbox-rules", { params: { path: { householdId } } })),
  });
}

/** A rule changes what the inbox suggests, and the rows it filed keep pointing at it. */
export function useSaveInboxRule(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, input }: { id?: string; input: InboxRuleInput }) =>
      id === undefined
        ? unwrap(await api.POST("/api/households/{householdId}/inbox-rules", { params: { path: { householdId } }, body: input }))
        : unwrap(
            await api.PUT("/api/households/{householdId}/inbox-rules/{ruleId}", {
              params: { path: { householdId, ruleId: id } },
              body: input,
            }),
          ),
    onSettled: () => {
      qc.invalidateQueries({ queryKey: keys.inboxRules(householdId) });
      invalidateInbox(qc, householdId);
    },
  });
}

export function useDeleteInboxRule(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/inbox-rules/{ruleId}", {
          params: { path: { householdId, ruleId: id }, query: { version } },
        }),
      ),
    onSettled: () => {
      qc.invalidateQueries({ queryKey: keys.inboxRules(householdId) });
      invalidateInbox(qc, householdId);
    },
  });
}

/** Files what the rules and the matcher can file among the pending rows, which may make or link records. */
export function useApplyInboxRules(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async () => unwrap(await api.POST("/api/households/{householdId}/bank-rows/apply-rules", { params: { path: { householdId } } })),
    onSettled: () => {
      qc.invalidateQueries({ queryKey: keys.inboxRules(householdId) });
      qc.invalidateQueries({ queryKey: keys.expenses(householdId) });
      qc.invalidateQueries({ queryKey: keys.income(householdId) });
      qc.invalidateQueries({ queryKey: keys.balances(householdId) });
      qc.invalidateQueries({ queryKey: keys.assets(householdId) });
      invalidateInbox(qc, householdId);
    },
  });
}

export function useHouseholdSettings(householdId: string) {
  return useQuery({
    queryKey: keys.settings(householdId),
    queryFn: async () => unwrap(await api.GET("/api/households/{householdId}/settings", { params: { path: { householdId } } })),
  });
}

export function useSaveHouseholdSettings(householdId: string) {
  const qc = useQueryClient();
  const invalidate = useInvalidateHousehold(householdId);
  return useMutation({
    mutationFn: async (settings: HouseholdSettings) =>
      unwrap(await api.PUT("/api/households/{householdId}/settings", { params: { path: { householdId } }, body: settings })),
    onSettled: () => {
      qc.invalidateQueries({ queryKey: keys.settings(householdId) });
      qc.invalidateQueries({ queryKey: keys.households });
      invalidate();
    },
  });
}

/** Every e-shop order, newest first; the Inbox shows those waiting for their payment and each drafted row's items. */
export function useOrders(householdId: string) {
  return useQuery({
    queryKey: keys.orders(householdId),
    queryFn: async () => unwrap(await api.GET("/api/households/{householdId}/orders", { params: { path: { householdId } } })),
  });
}

/** Orders whose bank row became [expenseId]: the expense's items. */
export function useExpenseOrders(householdId: string, expenseId: string | undefined) {
  return useQuery({
    queryKey: [...keys.orders(householdId), "expense", expenseId],
    enabled: expenseId !== undefined,
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/orders", { params: { path: { householdId }, query: { expenseId } } })),
  });
}

/** Reads an order from an email (.eml text or pasted text); matching it may draft a row's split. */
export function useReadOrderEmail(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (email: string) =>
      unwrap(await api.POST("/api/households/{householdId}/orders/email", { params: { path: { householdId } }, body: { email } })),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

/** The household's order mailbox and the emails the server received from it. */
export function useOrderMailbox(householdId: string) {
  return useQuery({
    queryKey: keys.orderMail(householdId),
    queryFn: async () =>
      unwrap(await api.GET("/api/households/{householdId}/order-mail", { params: { path: { householdId } } })),
  });
}

export function useCheckOrderMailbox(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async () =>
      unwrap(await api.POST("/api/households/{householdId}/order-mail/check", { params: { path: { householdId } } })),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useReadOrderMailAgain(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (mailId: string) =>
      unwrap(
        await api.POST("/api/households/{householdId}/order-mail/{mailId}/read", {
          params: { path: { householdId, mailId } },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useAssignOrderItems(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version, items }: { id: string; version: number; items: OrderItemAssignment[] }) =>
      unwrap(
        await api.PUT("/api/households/{householdId}/orders/{orderId}/items", {
          params: { path: { householdId, orderId: id } },
          body: { items, version },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

/** Matches an order to a pending row by hand, or with a null row unmatches it. */
export function useMatchOrder(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({
      id,
      version,
      row,
      expenseId = null,
    }: {
      id: string;
      version: number;
      row: BankRowRef | null;
      expenseId?: string | null;
    }) =>
      unwrap(
        await api.POST("/api/households/{householdId}/orders/{orderId}/match", {
          params: { path: { householdId, orderId: id } },
          body: { row, version, expenseId },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}

export function useDeleteOrder(householdId: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async ({ id, version }: { id: string; version: number }) =>
      unwrap(
        await api.DELETE("/api/households/{householdId}/orders/{orderId}", {
          params: { path: { householdId, orderId: id }, query: { version } },
        }),
      ),
    onSettled: () => invalidateInbox(qc, householdId),
  });
}
