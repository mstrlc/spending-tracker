import { useState } from "react";
import { PlusIcon } from "lucide-react";
import { Link } from "react-router";
import { useDeleteWant, useMembers, useMerchants, useSaveWant, useWants } from "../api/hooks";
import type { Want, WantsOverview, WantStatus } from "../api/types";
import { Chip, PersonLabel } from "../chips";
import { ExpenseForm } from "../expenses/ExpenseForm";
import { useHousehold } from "../households/HouseholdPages";
import { formatMonth, todayIso } from "../lib/dates";
import { formatAmount } from "../lib/money";
import { EmptyState, ErrorText, Money, PageHeader, PageIntro, RowMenu, Sheet, SkeletonRows, Summary, Surface, type RowAction } from "../ui";
import { usePendingDeleteIds, useUndoableDelete, useUndoableSave } from "../undo";
import { WantForm } from "./WantForm";
import { WantPicture } from "./WantPicture";
import { expenseFrom, fitLabel, SORTS, sortWants, STATUSES, wantToInput, type Sort } from "./wants";
import { Button } from "@/components/ui/button";
import { NativeSelect, NativeSelectOption } from "@/components/ui/native-select";
import { Tabs, TabsList, TabsTrigger } from "@/components/ui/tabs";

type Editor = { mode: "closed" } | { mode: "add" } | { mode: "edit"; want: Want } | { mode: "buy"; want: Want };

const JOINT = "joint";

export function WantsPage() {
  const household = useHousehold();
  const { currency } = household;
  const wants = useWants(household.id, todayIso());
  const members = useMembers(household.id).data ?? [];
  const merchants = useMerchants(household.id);
  const saveWant = useSaveWant(household.id);
  const deleteWant = useDeleteWant(household.id);
  const save = useUndoableSave("Want", saveWant, deleteWant);
  const remove = useUndoableDelete("Want", deleteWant);
  const pendingDeletes = usePendingDeleteIds();
  const [editor, setEditor] = useState<Editor>({ mode: "closed" });
  const close = () => setEditor({ mode: "closed" });
  const [status, setStatus] = useState<WantStatus>("wanted");
  const [sort, setSort] = useState<Sort>("newest");
  const [whose, setWhose] = useState("");

  const overview = wants.data;
  const all = (overview?.wants ?? []).filter((w) => !pendingDeletes.has(w.id));
  const shown = sortWants(
    all.filter((w) => w.status === status && (whose === "" || (w.ownerUserId ?? JOINT) === whose)),
    sort,
  );
  const amount = (minor: number) => <Money currency={currency}>{formatAmount(minor, currency)}</Money>;

  const move = (w: Want, to: WantStatus) => save.mutate({ id: w.id, input: wantToInput(w, { status: to }), previous: wantToInput(w) });
  const actions = (w: Want): RowAction[] => [
    { label: "Edit", onSelect: () => setEditor({ mode: "edit", want: w }) },
    // Paid by card, its expense comes through the Inbox.
    ...(w.status === "wanted"
      ? [
          { label: "Mark as bought, no expense", onSelect: () => move(w, "bought") },
          { label: "Don't want it", onSelect: () => move(w, "dropped") },
        ]
      : [{ label: "Want it again", onSelect: () => move(w, "wanted") }]),
    { label: "Delete", destructive: true, onSelect: () => remove.schedule({ id: w.id, version: w.version }) },
  ];

  return (
    <>
      <PageHeader title="Wants">
        <Button onClick={() => setEditor({ mode: "add" })} disabled={!overview}>
          <PlusIcon /> Add
        </Button>
      </PageHeader>
      <PageIntro>
        Things you'd like to buy. Each says when it fits without touching what your goals claim, going by the{" "}
        <Link to={`/h/${household.id}/forecast`} className="underline underline-offset-4">
          forecast
        </Link>
        .
      </PageIntro>

      {overview && overview.totalMinor > 0 && (
        <Summary
          items={[
            { label: "Free to spend now", value: overview.freeMinor === null ? "Unknown" : amount(overview.freeMinor) },
            { label: "Everything wanted", value: amount(overview.totalMinor) },
            overview.totalFit !== null && { label: "All of it fits", value: totalLabel(overview) },
          ]}
        />
      )}
      {overview && all.length > 0 && <Caveats overview={overview} />}

      <ErrorText error={wants.error} />
      <ErrorText error={save.error} />
      <ErrorText error={remove.error} />

      {all.length > 0 && (
        <div className="flex flex-wrap items-center gap-2">
          <Tabs value={status} onValueChange={(v) => setStatus(v as WantStatus)}>
            <TabsList>
              {(Object.keys(STATUSES) as WantStatus[]).map((s) => (
                <TabsTrigger key={s} value={s}>
                  {STATUSES[s]}
                  <span className="text-muted-foreground tabular-nums">{all.filter((w) => w.status === s).length}</span>
                </TabsTrigger>
              ))}
            </TabsList>
          </Tabs>
          <div className="ml-auto flex items-center gap-2">
            {members.length > 1 && (
              <NativeSelect aria-label="For" value={whose} onChange={(e) => setWhose(e.target.value)}>
                <NativeSelectOption value="">For anyone</NativeSelectOption>
                <NativeSelectOption value={JOINT}>Joint</NativeSelectOption>
                {members.map((m) => (
                  <NativeSelectOption key={m.userId} value={m.userId}>
                    {m.displayName}
                  </NativeSelectOption>
                ))}
              </NativeSelect>
            )}
            <NativeSelect aria-label="Sort by" value={sort} onChange={(e) => setSort(e.target.value as Sort)}>
              {(Object.keys(SORTS) as Sort[]).map((s) => (
                <NativeSelectOption key={s} value={s}>
                  {SORTS[s]}
                </NativeSelectOption>
              ))}
            </NativeSelect>
          </div>
        </div>
      )}

      {(wants.isPending || (overview && shown.length === 0)) && (
        <Surface>
          {wants.isPending ? (
            <SkeletonRows rows={3} />
          ) : all.length === 0 ? (
            <EmptyState title="Nothing wanted yet">Paste a product's link and the app fills in its name, price and picture.</EmptyState>
          ) : (
            <EmptyState title="Nothing here">Nothing matches what's picked above.</EmptyState>
          )}
        </Surface>
      )}
      {shown.length > 0 && (
        <ul className="grid grid-cols-[repeat(auto-fill,minmax(min(100%,15rem),1fr))] gap-4">
          {shown.map((w) => (
            <WantCard key={w.id} want={w} currency={currency} actions={actions(w)} onBuy={() => setEditor({ mode: "buy", want: w })}>
              {members.length > 1 && <PersonLabel members={members} userId={w.ownerUserId} className="text-xs text-muted-foreground" />}
            </WantCard>
          ))}
        </ul>
      )}

      <Sheet
        open={editor.mode !== "closed"}
        onClose={close}
        title={editor.mode === "edit" ? editor.want.name : editor.mode === "buy" ? "Bought it" : "Add want"}
      >
        {editor.mode === "add" && <WantForm onDone={close} />}
        {editor.mode === "edit" && <WantForm key={editor.want.id} want={editor.want} onDone={close} />}
        {/* The shop's usual category comes from the merchants, and the form reads its draft once. */}
        {editor.mode === "buy" && !merchants.isPending && (
          <ExpenseForm
            key={editor.want.id}
            once
            draft={expenseFrom(editor.want, merchants.data ?? [], todayIso())}
            onSaved={() => saveWant.mutate({ id: editor.want.id, input: wantToInput(editor.want, { status: "bought" }) })}
            onDone={close}
          />
        )}
      </Sheet>
    </>
  );
}

function totalLabel(overview: WantsOverview) {
  const { totalFit, totalFitMonth } = overview;
  if (totalFit === "now") return "Now";
  return totalFit === "later" && totalFitMonth ? `End of ${formatMonth(totalFitMonth)}` : "Not within a year";
}

/** What the answers rest on, when that's thinner than it looks. */
function Caveats({ overview }: { overview: WantsOverview }) {
  const household = useHousehold();
  const link = (to: string, text: string) => (
    <Link to={`/h/${household.id}/${to}`} className="underline underline-offset-4">
      {text}
    </Link>
  );
  if (overview.freeMinor === null) {
    return <Note>No account has a balance yet, so the app can't say what fits. Connect a bank, or add a balance to an account.</Note>;
  }
  return (
    <>
      {!overview.hasGoals && <Note>You have no {link("goals", "goals")}, so all your savings count as free to spend.</Note>}
      {!overview.hasPlannedIncome && <Note>No income is planned in the {link("forecast", "forecast")}, so money only goes down in it.</Note>}
      {overview.lowestMonth && (
        <Note>
          {formatMonth(overview.lowestMonth)} sets the limit: it ends with the least left beside your goals.
        </Note>
      )}
    </>
  );
}

function Note({ children }: { children: React.ReactNode }) {
  return <p className="max-w-prose text-sm text-muted-foreground">{children}</p>;
}

function WantCard({
  want: w,
  currency,
  actions,
  onBuy,
  children,
}: {
  want: Want;
  currency: string;
  actions: RowAction[];
  onBuy: () => void;
  children: React.ReactNode;
}) {
  const fit = w.fit && fitLabel(w.fit, w.fitMonth);
  return (
    <li className="flex flex-col overflow-hidden rounded-xl border bg-card">
      <WantPicture key={w.imageUrl} url={w.imageUrl} className="h-40 w-full border-b" />
      <div className="flex flex-1 flex-col gap-2 p-4">
        <div className="flex items-start gap-2">
          <div className="min-w-0 flex-1">
            <h2 className="line-clamp-2 font-medium" title={w.name}>
              {w.url ? (
                <a href={w.url} target="_blank" rel="noopener noreferrer" className="underline-offset-4 hover:underline">
                  {w.name}
                </a>
              ) : (
                w.name
              )}
            </h2>
            {w.shop && <p className="truncate text-xs text-muted-foreground">{w.shop}</p>}
          </div>
          <div className="-mt-1 -mr-2">
            <RowMenu label={w.name} actions={actions} />
          </div>
        </div>
        {w.notes && <p className="line-clamp-3 text-sm whitespace-pre-line text-muted-foreground">{w.notes}</p>}
        <div className="mt-auto flex flex-wrap items-center justify-between gap-2 pt-1">
          {w.priceMinor === null ? (
            <span className="text-sm text-muted-foreground">No price</span>
          ) : (
            <span className="text-lg">
              <Money currency={currency}>{formatAmount(w.priceMinor, currency)}</Money>
            </span>
          )}
          {children}
        </div>
        {fit && <Chip tone={fit.tone}>{fit.label}</Chip>}
        {w.status === "wanted" && (
          <Button variant="outline" size="sm" className="mt-1" onClick={onBuy} aria-label={`Bought ${w.name}`}>
            Bought it
          </Button>
        )}
      </div>
    </li>
  );
}
