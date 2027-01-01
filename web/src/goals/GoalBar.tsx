import type { Goal } from "../api/types";
import { percentSaved } from "./goal";
import { cn } from "@/lib/utils";

/** How much of the goal's target is assigned. */
export function GoalBar({ goal, className }: { goal: Pick<Goal, "name" | "savedMinor" | "targetMinor">; className?: string }) {
  const percent = percentSaved(goal);
  if (percent === null) return null;
  return (
    <div
      role="progressbar"
      aria-label={`${goal.name} saved`}
      aria-valuemin={0}
      aria-valuemax={100}
      aria-valuenow={percent}
      className={cn("h-1.5 overflow-hidden rounded-full bg-muted", className)}
    >
      <div className="h-full rounded-full bg-chart-1" style={{ width: `${percent}%` }} />
    </div>
  );
}
