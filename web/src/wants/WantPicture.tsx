import { useState } from "react";
import { PackageIcon } from "lucide-react";
import { pictureUrl } from "./wants";
import { cn } from "@/lib/utils";

/** The product's picture from the shop's site, which isn't told who asked; a package when there's none or it doesn't load. */
export function WantPicture({ url, className }: { url: string; className?: string }) {
  const [failed, setFailed] = useState(false);
  if (!url || failed) {
    return (
      <span className={cn("flex items-center justify-center bg-muted text-muted-foreground", className)} aria-hidden="true">
        <PackageIcon className="size-6" strokeWidth={1.5} />
      </span>
    );
  }
  return (
    <img
      src={pictureUrl(url)}
      alt=""
      loading="lazy"
      referrerPolicy="no-referrer"
      className={cn("bg-white object-contain p-2", className)}
      onError={() => setFailed(true)}
    />
  );
}
