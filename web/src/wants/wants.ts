import type { ExpenseDraft } from "../expenses/ExpenseForm";
import type { Merchant, Want, WantFit, WantInput, WantStatus } from "../api/types";
import type { Tone } from "../chips";
import { formatMonth } from "../lib/dates";

/** When something can be bought without touching the goals' money, now or in any month of the coming year. */
export function fitLabel(fit: WantFit, month: string | null): { label: string; tone: Tone } {
  if (fit === "now") return { label: "Fits now", tone: "income" };
  // The forecast only knows how months end.
  if (fit === "later" && month) return { label: `By the end of ${formatMonth(month)}`, tone: "warning" };
  return { label: "Not within a year", tone: "neutral" };
}

export function wantToInput(w: Want, changes: Partial<WantInput> = {}): WantInput {
  return {
    name: w.name,
    url: w.url,
    imageUrl: w.imageUrl,
    shop: w.shop,
    priceMinor: w.priceMinor,
    categoryId: w.categoryId,
    ownerUserId: w.ownerUserId,
    notes: w.notes,
    status: w.status,
    version: w.version,
    ...changes,
  };
}

/** The expense buying it makes: at the shop, or named after the thing when nobody said where it's from. */
export function expenseFrom(w: Want, merchants: Merchant[], date: string): ExpenseDraft {
  const merchant = w.shop || w.name;
  const known = merchants.find((m) => m.name.toLowerCase() === merchant.toLowerCase());
  return {
    date,
    amountMinor: w.priceMinor ?? undefined,
    merchant: known?.name ?? merchant,
    categoryId: w.categoryId ?? known?.defaultCategoryId ?? null,
    paidByUserId: w.ownerUserId,
    notes: w.shop ? w.name : "",
  };
}

export const SORTS = { newest: "Newest", cheapest: "Cheapest", priciest: "Most expensive" } as const;
export type Sort = keyof typeof SORTS;

/** [wants] come newest first; ones without a price go last when sorting by it. */
export function sortWants(wants: Want[], sort: Sort): Want[] {
  if (sort === "newest") return wants;
  const sign = sort === "cheapest" ? 1 : -1;
  return [...wants].sort((a, b) => {
    if (a.priceMinor === null || b.priceMinor === null) return Number(a.priceMinor === null) - Number(b.priceMinor === null);
    return sign * (a.priceMinor - b.priceMinor);
  });
}

export const STATUSES: Record<WantStatus, string> = { wanted: "Wanted", bought: "Bought", dropped: "Dropped" };

/** Browsers don't load http pictures into an https page, and shops serve them both ways. */
export const pictureUrl = (url: string) => url.replace(/^http:/i, "https:");
