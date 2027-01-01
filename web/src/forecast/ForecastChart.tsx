import { useEffect, useState, type ReactNode } from "react";
import type { Forecast, ForecastMonth } from "../api/types";
import { niceTicks } from "../assets/HistoryChart";
import { formatMonth } from "../lib/dates";
import { formatAmount, fractionDigits } from "../lib/money";
import { reachedByMonth } from "./forecast";
import { cn } from "@/lib/utils";

const HEIGHT = 260;
const PAD = { top: 14, right: 14, bottom: 22, left: 8 };

/** "Mar 27" for the axis. */
function tickLabel(month: string): string {
  const [year, m] = month.split("-").map(Number);
  return new Date(year, m - 1, 1).toLocaleDateString(undefined, { month: "short", year: "2-digit" });
}

/** "728K", "1.03M": enough digits to tell the axis's steps and a range's ends apart. */
const compact = (minor: number, currency: string) =>
  new Intl.NumberFormat(undefined, { notation: "compact", maximumSignificantDigits: 3 }).format(minor / 10 ** fractionDigits(currency));

/**
 * Money at hand at each month's end, with the range it will likely end in, against what the goals claim by then. A dot
 * on the goals' line marks a month in which one is reached. Hover, tap or use the arrow keys to read a month; the
 * page's table has the same figures.
 */
export function ForecastChart({ forecast, currency }: { forecast: Forecast; currency: string }) {
  const [plot, setPlot] = useState<HTMLDivElement | null>(null);
  const [width, setWidth] = useState(0);
  const [hover, setHover] = useState<number | null>(null);

  useEffect(() => {
    if (!plot) return;
    const observer = new ResizeObserver(([entry]) => setWidth(entry.contentRect.width));
    observer.observe(plot);
    return () => observer.disconnect();
  }, [plot]);

  const { months } = forecast;
  if (months.length < 2) return null;
  const hasGoals = months.some((m) => m.goalsMinor > 0);
  const hasRange = months.some((m) => m.lowMinor !== null);
  const reached = reachedByMonth(forecast.goals);

  const values = months.flatMap((m) => [m.endMinor, m.lowMinor ?? m.endMinor, m.highMinor ?? m.endMinor, m.goalsMinor]);
  const grid = niceTicks(Math.min(0, ...values), Math.max(0, ...values));
  const min = grid[0];
  const max = grid[grid.length - 1];
  const plotWidth = Math.max(0, width - PAD.left - PAD.right);
  const bottom = HEIGHT - PAD.bottom;
  const x = (i: number) => PAD.left + (i / (months.length - 1)) * plotWidth;
  const y = (minor: number) => PAD.top + (1 - (minor - min) / (max - min)) * (bottom - PAD.top);
  const path = (pick: (m: ForecastMonth) => number) => months.map((m, i) => `${i ? "L" : "M"}${x(i).toFixed(1)},${y(pick(m)).toFixed(1)}`).join("");
  const range = `${path((m) => m.highMinor ?? m.endMinor)}${months
    .map((m, i) => `L${x(i).toFixed(1)},${y(m.lowMinor ?? m.endMinor).toFixed(1)}`)
    .reverse()
    .join("")}Z`;
  const tickCount = Math.max(2, Math.min(months.length, Math.floor(plotWidth / 90)));
  const ticks = [...new Set(Array.from({ length: tickCount }, (_, i) => Math.round((i * (months.length - 1)) / (tickCount - 1))))];

  const index = hover === null ? null : Math.min(hover, months.length - 1);
  const shown = index === null ? null : months[index];
  const last = months[months.length - 1];

  function track(clientX: number) {
    const at = clientX - (plot?.getBoundingClientRect().left ?? 0) - PAD.left;
    setHover(Math.max(0, Math.min(months.length - 1, Math.round((at / Math.max(1, plotWidth)) * (months.length - 1)))));
  }

  function step(key: string) {
    if (key === "Escape") return setHover(null);
    const by = key === "ArrowRight" ? 1 : key === "ArrowLeft" ? -1 : 0;
    if (by) setHover(index === null ? (by > 0 ? 0 : months.length - 1) : Math.max(0, Math.min(months.length - 1, index + by)));
  }

  const money = (minor: number) => formatAmount(minor, currency);

  return (
    <figure className="flex flex-col gap-3">
      <figcaption className="flex flex-wrap gap-x-5 gap-y-1 text-xs text-muted-foreground">
        <Key swatch={<span className="w-3 border-t-2 border-(--chart-worth)" />}>Money at hand</Key>
        {hasRange && <Key swatch={<span className="size-2.5 rounded-sm bg-(--chart-worth)/20" />}>Where it will likely be</Key>}
        {hasGoals && <Key swatch={<span className="w-3 border-t-2 border-dashed border-muted-foreground" />}>Goals claim</Key>}
        {hasGoals && reached.size > 0 && <Key swatch={<span className="size-2 rounded-full bg-foreground" />}>A goal is reached</Key>}
      </figcaption>
      <div
        ref={setPlot}
        className="relative touch-pan-y rounded-md outline-none select-none focus-visible:ring-2 focus-visible:ring-ring/50"
        style={{ height: HEIGHT }}
        role="img"
        tabIndex={0}
        aria-label={`Money at hand goes from ${money(months[0].endMinor)} at the end of ${formatMonth(months[0].month)} to ${money(last.endMinor)} ${currency} at the end of ${formatMonth(last.month)}`}
        onPointerMove={(e) => track(e.clientX)}
        onPointerDown={(e) => track(e.clientX)}
        onPointerLeave={() => setHover(null)}
        onBlur={() => setHover(null)}
        onKeyDown={(e) => step(e.key)}
      >
        {width > 0 && (
          <svg width={width} height={HEIGHT} aria-hidden="true">
            {grid.map((v) => (
              <g key={v}>
                <line
                  className={v === 0 ? "stroke-muted-foreground/40" : "stroke-border"}
                  strokeDasharray={v === 0 ? undefined : "2 4"}
                  x1={PAD.left}
                  x2={width - PAD.right}
                  y1={y(v)}
                  y2={y(v)}
                />
                {v !== min && (
                  <text className="fill-muted-foreground text-[10px]" x={PAD.left} y={y(v) - 4}>
                    {compact(v, currency)}
                  </text>
                )}
              </g>
            ))}
            {hasRange && <path className="fill-(--chart-worth) opacity-15" d={range} />}
            {hasGoals && <path className="fill-none stroke-muted-foreground [stroke-dasharray:5_4]" strokeWidth={2} d={path((m) => m.goalsMinor)} />}
            <path className="fill-none stroke-(--chart-worth)" strokeWidth={2.25} strokeLinejoin="round" d={path((m) => m.endMinor)} />
            {hasGoals &&
              months.map((m, i) =>
                reached.has(m.month) ? (
                  <circle key={m.month} className="fill-foreground stroke-card" strokeWidth={2} cx={x(i)} cy={y(m.goalsMinor)} r={5} />
                ) : null,
              )}
            {ticks.map((i) => (
              <text
                key={i}
                className="fill-muted-foreground text-[11px]"
                x={x(i)}
                y={HEIGHT - 6}
                textAnchor={i === 0 ? "start" : i === months.length - 1 ? "end" : "middle"}
              >
                {tickLabel(months[i].month)}
              </text>
            ))}
            {shown && index !== null && (
              <g>
                <line className="stroke-muted-foreground/50" x1={x(index)} x2={x(index)} y1={PAD.top} y2={bottom} />
                <circle className="fill-(--chart-worth) stroke-card" strokeWidth={2} cx={x(index)} cy={y(shown.endMinor)} r={5} />
              </g>
            )}
          </svg>
        )}
        {shown && index !== null && (
          <div
            className="pointer-events-none absolute top-1 z-10 min-w-52 rounded-lg border bg-popover px-3 py-2 text-xs text-popover-foreground shadow-md"
            style={x(index) > width / 2 ? { right: width - x(index) + 12 } : { left: x(index) + 12 }}
          >
            <div className="mb-1.5 font-medium">End of {formatMonth(shown.month)}</div>
            <Row label="Money at hand">
              <span className="font-medium">{money(shown.endMinor)}</span>
            </Row>
            {shown.lowMinor !== null && shown.highMinor !== null && (
              <Row label="Likely">
                {compact(shown.lowMinor, currency)} to {compact(shown.highMinor, currency)}
              </Row>
            )}
            {hasGoals && <Row label="Goals claim">{money(shown.goalsMinor)}</Row>}
            {hasGoals && (
              <Row label="Not claimed">
                <span className={cn(shown.freeMinor < 0 && "text-destructive")}>{money(shown.freeMinor)}</span>
              </Row>
            )}
            {reached.get(shown.month)?.map((name) => (
              <p key={name} className="mt-1.5 max-w-52 border-t pt-1.5">
                {name} is reached
              </p>
            ))}
          </div>
        )}
      </div>
    </figure>
  );
}

function Key({ swatch, children }: { swatch: ReactNode; children: ReactNode }) {
  return (
    <span className="flex items-center gap-1.5">
      <span className="flex" aria-hidden="true">
        {swatch}
      </span>
      {children}
    </span>
  );
}

function Row({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex items-center justify-between gap-4">
      <span className="text-muted-foreground">{label}</span>
      <span className="amount">{children}</span>
    </div>
  );
}
