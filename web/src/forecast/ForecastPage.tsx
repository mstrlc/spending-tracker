import { useState } from "react";
import { PlusIcon } from "lucide-react";
import { Link } from "react-router";
import { useDeletePlannedItem, useForecast, useMembers } from "../api/hooks";
import type { Forecast, PlannedItem } from "../api/types";
import { Chip, PersonLabel } from "../chips";
import { useHousehold } from "../households/HouseholdPages";
import { formatDate, formatMonth, todayIso } from "../lib/dates";
import { formatAmount } from "../lib/money";
import { EmptyState, ErrorText, Money, PageHeader, PageIntro, RowMenu, Sheet, SkeletonRows, Summary, Surface } from "../ui";
import { usePendingDeleteIds, useUndoableDelete } from "../undo";
import { describeWhen, hasIncomeAhead, isOver } from "./forecast";
import { ForecastChart } from "./ForecastChart";
import { PlannedItemForm } from "./PlannedItemForm";
import { Button } from "@/components/ui/button";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { cn } from "@/lib/utils";

const RANGES = [
  { months: 6, label: "6M", name: "6 months" },
  { months: 12, label: "1Y", name: "1 year" },
  { months: 24, label: "2Y", name: "2 years" },
  { months: 60, label: "5Y", name: "5 years" },
];

type Editor = { mode: "closed" } | { mode: "add" } | { mode: "edit"; item: PlannedItem };

export function ForecastPage() {
  const household = useHousehold();
  const { currency } = household;
  const today = todayIso();
  const [range, setRange] = useState(12);
  const query = useForecast(household.id, today, range);
  const members = useMembers(household.id).data ?? [];
  const remove = useUndoableDelete("Planned item", useDeletePlannedItem(household.id));
  const pendingDeletes = usePendingDeleteIds();
  const [editor, setEditor] = useState<Editor>({ mode: "closed" });
  const close = () => setEditor({ mode: "closed" });

  const forecast = query.data;
  const planned = (forecast?.planned ?? []).filter((p) => !pendingDeletes.has(p.id));
  const payments = forecast?.goalPayments ?? [];
  const last = forecast?.months.at(-1);
  const amount = (minor: number) => <Money currency={currency}>{formatAmount(minor, currency)}</Money>;

  return (
    <>
      <PageHeader title="Forecast">
        <Button onClick={() => setEditor({ mode: "add" })}>
          <PlusIcon /> Plan money
        </Button>
      </PageHeader>
      <PageIntro>
        Money at hand at the end of the coming months: what you plan to come in and go out, your recurring payments, and everyday spending as
        in a typical month.
      </PageIntro>

      {forecast && last && (
        <Summary
          items={[
            { label: `End of ${formatMonth(last.month)}`, value: amount(last.endMinor) },
            forecast.goals.length > 0 && { label: "Of that, not claimed by goals", value: amount(last.freeMinor) },
            forecast.startMinor !== null && { label: "Today", value: amount(forecast.startMinor) },
          ]}
        />
      )}
      {forecast && <Notices forecast={forecast} today={today} />}
      <ErrorText error={query.error} />
      <ErrorText error={remove.error} />

      {query.isPending && (
        <Surface>
          <SkeletonRows rows={4} />
        </Surface>
      )}
      {forecast && last && (
        <section className={cn("flex flex-col gap-3 transition-opacity", query.isPlaceholderData && "opacity-60")} aria-busy={query.isPlaceholderData}>
          <div role="group" aria-label="How far ahead" className="flex self-start rounded-lg bg-muted p-0.5">
            {RANGES.map((r) => (
              <button
                key={r.months}
                type="button"
                aria-label={r.name}
                aria-pressed={range === r.months}
                onClick={() => setRange(r.months)}
                className={cn(
                  "rounded-md px-2.5 py-1 text-xs font-medium text-muted-foreground transition-colors outline-none hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring/50",
                  range === r.months && "bg-background text-foreground shadow-sm",
                )}
              >
                {r.label}
              </button>
            ))}
          </div>
          <Surface className="p-4">
            <ForecastChart forecast={forecast} currency={currency} />
          </Surface>
        </section>
      )}

      {forecast && (
        <section className="flex flex-col gap-3">
          <h2 className="font-medium">Planned money</h2>
          <Surface>
            {planned.length + payments.length === 0 ? (
              <EmptyState title="Nothing planned yet">
                Add your salaries first, then one-offs like a holiday. Recurring payments are included already.
              </EmptyState>
            ) : (
              <Table>
                <TableHeader>
                  <TableRow className="hover:bg-transparent">
                    <TableHead>What</TableHead>
                    {members.length > 1 && <TableHead className="max-md:hidden">Whose</TableHead>}
                    <TableHead className="text-right">Amount</TableHead>
                    <TableHead className="w-12">
                      <span className="sr-only">Actions</span>
                    </TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  {planned.map((p) => {
                    const over = isOver(p, today);
                    const goal = forecast.goals.find((g) => g.goalId === p.goalId);
                    return (
                      <TableRow key={p.id} className={cn("cursor-pointer", over && "text-muted-foreground")} onClick={() => setEditor({ mode: "edit", item: p })}>
                        <TableCell className="whitespace-normal">
                          <div className="flex flex-wrap items-center gap-2 font-medium">
                            {p.name}
                            {over && <Chip>Over</Chip>}
                          </div>
                          <div className="text-xs text-muted-foreground">
                            {describeWhen(p)}
                            {goal && `, paid from ${goal.name}`}
                          </div>
                        </TableCell>
                        {members.length > 1 && (
                          <TableCell className="max-md:hidden">
                            <PersonLabel members={members} userId={p.ownerUserId} />
                          </TableCell>
                        )}
                        <TableCell className={cn("amount text-right", p.kind === "income" && !over && "text-(--tone-income)")}>
                          {p.kind === "income" ? "+" : "−"}
                          {formatAmount(p.amountMinor, currency)}
                        </TableCell>
                        <TableCell className="text-right" onClick={(e) => e.stopPropagation()}>
                          <RowMenu
                            label={p.name}
                            actions={[
                              { label: "Edit", onSelect: () => setEditor({ mode: "edit", item: p }) },
                              { label: "Delete", destructive: true, onSelect: () => remove.schedule({ id: p.id, version: p.version }) },
                            ]}
                          />
                        </TableCell>
                      </TableRow>
                    );
                  })}
                  {payments.map((p) => (
                    <TableRow key={p.lineId}>
                      <TableCell className="whitespace-normal">
                        <div className="flex flex-wrap items-center gap-2 font-medium">
                          {p.name}
                          {p.date <= today && <Chip tone="warning">Overdue</Chip>}
                        </div>
                        <div className="text-xs text-muted-foreground">
                          {formatDate(p.date)}, from the budget of{" "}
                          <Link to={`/h/${household.id}/goals/${p.goalId}`} className="underline underline-offset-4">
                            {p.goalName}
                          </Link>
                        </div>
                      </TableCell>
                      {members.length > 1 && <TableCell className="max-md:hidden" />}
                      <TableCell className="amount text-right">−{formatAmount(p.amountMinor, currency)}</TableCell>
                      <TableCell />
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            )}
          </Surface>
        </section>
      )}

      {forecast && last && forecast.goals.length > 0 && <GoalsSection forecast={forecast} currency={currency} until={last.month} />}
      {forecast && last && <MonthsSection forecast={forecast} currency={currency} />}

      <Sheet open={editor.mode !== "closed"} onClose={close} title={editor.mode === "edit" ? editor.item.name : "Plan money"}>
        {editor.mode === "add" && <PlannedItemForm onDone={close} />}
        {editor.mode === "edit" && <PlannedItemForm key={editor.item.id} item={editor.item} onDone={close} />}
      </Sheet>
    </>
  );
}

/** What to know before trusting the line, the most pressing first. */
function Notices({ forecast, today }: { forecast: Forecast; today: string }) {
  if (forecast.startMinor === null) {
    return (
      <p className="max-w-prose text-sm text-muted-foreground">
        No account has a balance yet, so there's nothing to start from. Connect a bank, or add a balance to an account.
      </p>
    );
  }
  return (
    <div className="flex max-w-prose flex-col gap-2 text-sm">
      {!hasIncomeAhead(forecast, today) && (
        <p role="status">No income is planned, so the forecast only counts what goes out. Plan your salaries to make it useful.</p>
      )}
      {forecast.emptyMonth ? (
        <p className="text-destructive" role="status">
          Money at hand runs out in {formatMonth(forecast.emptyMonth)}.
        </p>
      ) : (
        forecast.shortMonth && (
          <p className="text-destructive" role="status">
            From {formatMonth(forecast.shortMonth)} your goals claim more than there will be. Lower a monthly plan or move a date.
          </p>
        )
      )}
      {forecast.basedOnMonths < 3 && (
        <p className="text-muted-foreground">
          {forecast.basedOnMonths === 0
            ? "There's no full month of spending yet, so everyday spending isn't included."
            : "Everyday spending rests on less than three months, so take it as a rough guess."}
        </p>
      )}
    </div>
  );
}

/** When each goal gets there if every plan is kept, those with the higher priority served first. */
function GoalsSection({ forecast, currency, until }: { forecast: Forecast; currency: string; until: string }) {
  const household = useHousehold();
  return (
    <section className="flex flex-col gap-3">
      <div className="flex items-baseline justify-between gap-3">
        <h2 className="font-medium">Goals</h2>
        <Link to={`/h/${household.id}/goals`} className="text-sm font-medium underline underline-offset-4">
          See goals
        </Link>
      </div>
      <Surface>
        <Table>
          <TableBody>
            {forecast.goals.map((g) => (
              <TableRow key={g.goalId}>
                <TableCell className="font-medium whitespace-normal">{g.name}</TableCell>
                <TableCell className="text-right whitespace-normal">
                  {g.reachedMonth ? `Reached by the end of ${formatMonth(g.reachedMonth)}` : <span className="text-muted-foreground">Not by {formatMonth(until)}</span>}
                  {g.shortMonth && (
                    <div className="text-xs text-destructive">
                      Short from {formatMonth(g.shortMonth)}, by up to <span className="amount">{formatAmount(g.shortMinor, currency)}</span>
                    </div>
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </Surface>
    </section>
  );
}

/** The figures behind the chart. */
function MonthsSection({ forecast, currency }: { forecast: Forecast; currency: string }) {
  const { months } = forecast;
  const cards = months[0].cardsMinor;
  const withGoals = forecast.goals.length > 0;
  const cell = (minor: number, className?: string) => (
    <TableCell className={cn("amount text-right", minor === 0 && "text-muted-foreground", className)}>{formatAmount(minor, currency)}</TableCell>
  );
  return (
    <section className="flex flex-col gap-3">
      <h2 className="font-medium">Month by month</h2>
      <Surface>
        <Table>
          <TableHeader>
            <TableRow className="hover:bg-transparent">
              <TableHead>Month</TableHead>
              <TableHead className="text-right max-md:hidden">Income</TableHead>
              <TableHead className="text-right max-lg:hidden">Recurring</TableHead>
              <TableHead className="text-right max-lg:hidden">Everyday</TableHead>
              <TableHead className="text-right max-lg:hidden">Planned</TableHead>
              <TableHead className="text-right max-lg:hidden">Invested</TableHead>
              <TableHead className="text-right">At hand</TableHead>
              {withGoals && <TableHead className="text-right">Not claimed</TableHead>}
            </TableRow>
          </TableHeader>
          <TableBody>
            {months.map((m, i) => (
              <TableRow key={m.month}>
                <TableCell className="whitespace-normal">
                  {formatMonth(m.month)}
                  {i === 0 && <div className="text-xs text-muted-foreground">From today on</div>}
                </TableCell>
                {cell(m.incomeMinor, "max-md:hidden")}
                {cell(m.recurringMinor, "max-lg:hidden")}
                {cell(m.otherSpendingMinor, "max-lg:hidden")}
                {cell(m.plannedMinor, "max-lg:hidden")}
                {cell(m.investedMinor, "max-lg:hidden")}
                {cell(m.endMinor, cn("font-medium", m.endMinor < 0 && "text-destructive"))}
                {withGoals && cell(m.freeMinor, cn(m.freeMinor < 0 && "text-destructive"))}
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </Surface>
      <p className="max-w-prose text-xs text-muted-foreground">
        {cards > 0 && (
          <>
            {formatMonth(months[0].month)} also pays off <span className="amount">{formatAmount(cards, currency)}</span> owed on credit cards.{" "}
          </>
        )}
        {forecast.basedOnMonths > 0 &&
          `Everyday spending is the average of ${forecast.basedOnMonths === 1 ? "one past month" : `${forecast.basedOnMonths} past months`} without recurring payments. Invested is what usually goes into assets and loans. `}
        Interest, price changes and inflation aren't counted.
      </p>
    </section>
  );
}
