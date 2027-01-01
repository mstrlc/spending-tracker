import { useState, type FormEvent } from "react";
import { useCategories, useDeleteWant, useMembers, usePreviewWant, useSaveWant } from "../api/hooks";
import type { Want } from "../api/types";
import { categoryTree, spendingCategories } from "../categories/tree";
import { useHousehold } from "../households/HouseholdPages";
import { formatMoney, parseMoney, toInputValue } from "../lib/money";
import { ErrorText, Field, FormError, SheetBody, SubmitButton } from "../ui";
import { useUndoableDelete, useUndoableSave } from "../undo";
import { wantToInput } from "./wants";
import { WantPicture } from "./WantPicture";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { NativeSelect, NativeSelectOptGroup, NativeSelectOption } from "@/components/ui/native-select";
import { Textarea } from "@/components/ui/textarea";

const FIELDS = ["url", "name", "priceMinor", "shop", "imageUrl", "categoryId", "ownerUserId", "notes"];

/** Adds something to buy, filled in from its link when the shop's page can be read, or edits [want]. */
export function WantForm({ want, onDone }: { want?: Want; onDone: () => void }) {
  const household = useHousehold();
  const { currency } = household;
  const members = useMembers(household.id).data ?? [];
  const categories = useCategories(household.id).data ?? [];
  const saveWant = useSaveWant(household.id);
  const deleteWant = useDeleteWant(household.id);
  const save = useUndoableSave("Want", saveWant, deleteWant);
  const remove = useUndoableDelete("Want", deleteWant);
  const preview = usePreviewWant(household.id);

  const [url, setUrl] = useState(want?.url ?? "");
  const [name, setName] = useState(want?.name ?? "");
  const [price, setPrice] = useState(want?.priceMinor != null ? toInputValue(want.priceMinor, currency) : "");
  const [shop, setShop] = useState(want?.shop ?? "");
  const [imageUrl, setImageUrl] = useState(want?.imageUrl ?? "");
  const [categoryId, setCategoryId] = useState(want?.categoryId ?? "");
  const [ownerUserId, setOwnerUserId] = useState(want?.ownerUserId ?? "");
  const [notes, setNotes] = useState(want?.notes ?? "");
  const [hint, setHint] = useState<string | null>(null);

  const tree = categoryTree(spendingCategories(categories).filter((c) => !c.archived || c.id === want?.categoryId));
  const read = preview.data;

  /** What the page says replaces what's there; what it doesn't say stays. */
  function fillIn() {
    if (!url.trim() || preview.isPending) return;
    preview.mutate(url.trim(), {
      onSuccess: (page) => {
        setUrl(page.url);
        if (page.name) setName(page.name);
        if (page.shop) setShop(page.shop);
        if (page.imageUrl) setImageUrl(page.imageUrl);
        if (page.priceMinor !== null) setPrice(toInputValue(page.priceMinor, currency));
      },
    });
  }

  function submit(e: FormEvent) {
    e.preventDefault();
    const priceMinor = price.trim() ? parseMoney(price, currency) : null;
    if (price.trim() && (priceMinor === null || priceMinor <= 0)) return setHint("Enter a price, like 1299, or leave it empty.");
    setHint(null);
    save.mutate(
      {
        id: want?.id,
        input: {
          name,
          url: url.trim(),
          imageUrl: imageUrl.trim(),
          shop,
          priceMinor,
          categoryId: categoryId || null,
          ownerUserId: ownerUserId || null,
          notes,
          status: want?.status ?? "wanted",
          version: want?.version,
        },
        previous: want ? wantToInput(want) : undefined,
      },
      { onSuccess: onDone },
    );
  }

  function handleDelete() {
    if (!want) return;
    remove.schedule({ id: want.id, version: want.version });
    onDone();
  }

  return (
    <form onSubmit={submit} className="flex flex-1 flex-col" aria-label={want ? "Edit want" : "Add want"}>
      <SheetBody
        footer={
          <>
            {want && (
              <Button type="button" variant="ghost" className="text-destructive" onClick={handleDelete} disabled={remove.isPending}>
                Delete
              </Button>
            )}
            <span className="flex-1" />
            <Button type="button" variant="outline" onClick={onDone}>
              Cancel
            </Button>
            <SubmitButton disabled={save.isPending}>{want ? "Save" : "Add"}</SubmitButton>
          </>
        }
      >
        <div className="flex items-end gap-2">
          <Field label="Link (optional)" name="url" error={preview.error ?? save.error} className="flex-1">
            <Input data-autofocus type="url" inputMode="url" maxLength={2000} placeholder="https://…" value={url} onChange={(e) => setUrl(e.target.value)} />
          </Field>
          {!preview.error && (
            <Button type="button" variant="outline" onClick={fillIn} disabled={!url.trim() || preview.isPending}>
              {preview.isPending ? "Reading…" : "Fill in"}
            </Button>
          )}
        </div>
        {preview.error && (
          <Button type="button" variant="outline" className="self-start" onClick={fillIn} disabled={!url.trim() || preview.isPending}>
            Try again
          </Button>
        )}
        {read && (
          <p className="-mt-2 text-xs text-muted-foreground" role="status">
            {read.priceMinor === null
              ? "Filled in from the page, which doesn't say the price."
              : read.originalPriceMinor !== null && read.originalCurrency
                ? `Filled in from the page; it costs ${formatMoney(read.originalPriceMinor, read.originalCurrency)} there.`
                : "Filled in from the page."}
          </p>
        )}
        <Field label="Name" name="name" error={save.error}>
          <Input required maxLength={200} placeholder="e.g. Bike helmet" value={name} onChange={(e) => setName(e.target.value)} />
        </Field>
        <div className="grid grid-cols-2 gap-3">
          <Field label={`Price (${currency})`} name="priceMinor" error={save.error} hint={hint}>
            <Input inputMode="decimal" className="amount" placeholder="Unknown" value={price} onChange={(e) => setPrice(e.target.value)} />
          </Field>
          <Field label="Shop" name="shop" error={save.error}>
            <Input maxLength={200} value={shop} onChange={(e) => setShop(e.target.value)} />
          </Field>
        </div>
        <Field label="For" name="ownerUserId" error={save.error}>
          <NativeSelect className="w-full" value={ownerUserId} onChange={(e) => setOwnerUserId(e.target.value)}>
            <NativeSelectOption value="">Joint</NativeSelectOption>
            {members.map((m) => (
              <NativeSelectOption key={m.userId} value={m.userId}>
                {m.displayName}
              </NativeSelectOption>
            ))}
          </NativeSelect>
        </Field>
        <Field label="Category" name="categoryId" error={save.error}>
          <NativeSelect className="w-full" value={categoryId} onChange={(e) => setCategoryId(e.target.value)}>
            <NativeSelectOption value="">The shop's usual one</NativeSelectOption>
            {tree.map((parent) => (
              <NativeSelectOptGroup key={parent.id} label={parent.name}>
                <NativeSelectOption value={parent.id}>{parent.name}</NativeSelectOption>
                {parent.children.map((child) => (
                  <NativeSelectOption key={child.id} value={child.id}>
                    {child.name}
                  </NativeSelectOption>
                ))}
              </NativeSelectOptGroup>
            ))}
          </NativeSelect>
        </Field>
        <Field label="Note" name="notes" error={save.error}>
          <Textarea maxLength={2000} rows={2} value={notes} onChange={(e) => setNotes(e.target.value)} />
        </Field>
        <div className="flex items-end gap-3">
          <Field label="Picture link" name="imageUrl" error={save.error} className="flex-1">
            <Input type="url" inputMode="url" maxLength={2000} placeholder="https://…" value={imageUrl} onChange={(e) => setImageUrl(e.target.value)} />
          </Field>
          {imageUrl && <WantPicture key={imageUrl} url={imageUrl} className="size-14 rounded-md border" />}
        </div>
        <FormError error={save.error} fields={FIELDS} />
        <ErrorText error={remove.error} />
      </SheetBody>
    </form>
  );
}
