// Personal error correction of the trend model: the next point forecast is moved
// by the user's own past errors (actual − predicted) from the same 6-hour part of
// the local day, shrunk towards zero: sum / (count + k). Evaluated offline in
// GlucoGuard (scripts/eval_q3_app_calib.py), and checked again on the 30-minute
// stack; the post-meal model is not corrected.

import { HORIZONS, type ForecastMeal, type ForecastReading } from "./forecast.ts";

const MIN = 60_000;
const DAY = 24 * 60 * MIN;
export const SPACING = 15 * MIN; // at most one past forecast per slot, the spacing k stands for
export const CALIB_K = 48; // 720 / 15
/** Only errors known in the last 3 days count, so the work does not grow with the history. */
export const CALIB_WINDOW = 3 * DAY;
const MATCH = 7.5 * MIN;
const BLOCK_HOURS = 6;
const MAX_CACHED = 5000;

export interface Residual {
  origin: number; // when the forecast was made, UTC ms
  known: number; // time of the reading that answered it
  value: number; // actual − predicted, mg/dL
}

const block = (ts: number) => Math.floor(new Date(ts).getHours() / BLOCK_HOURS);

/** The correction for a forecast made at `t`; 0 without any usable error. */
export function offsetFrom(residuals: readonly Residual[], t: number): number {
  const part = block(t);
  let sum = 0;
  let count = 0;
  for (const r of residuals) {
    if (r.known > t || r.known <= t - CALIB_WINDOW || block(r.origin) !== part) continue;
    sum += r.value;
    count++;
  }
  return count ? sum / (count + CALIB_K) : 0;
}

/** The uncorrected trend model at a past origin: point by horizon minutes, or null. */
export type PastForecast = (
  history: readonly ForecastReading[],
  eaten: readonly ForecastMeal[],
  t: number,
) => ReadonlyMap<number, number> | null;

// Past forecasts are slow to recompute. `inputs` detects readings or meals changed since;
// `checked` is the rows array they were last compared with, so one request compares once.
interface Past {
  inputs: string;
  checked: readonly ForecastReading[];
  points: ReadonlyMap<number, number> | null;
}
const cache = new WeakMap<object, Map<number, Past>>();

/** First index whose time is not before `ts`. */
function lowerBound(rows: readonly ForecastReading[], ts: number): number {
  let low = 0;
  let high = rows.length;
  while (low < high) {
    const mid = (low + high) >> 1;
    if (rows[mid]!.ts < ts) low = mid + 1;
    else high = mid;
  }
  return low;
}

/**
 * The past errors usable at `t`, by horizon minutes. `rows` (sorted by time) and
 * `meals` must reach `history` further back than the oldest origin used, which is
 * about CALIB_WINDOW before `t`; neither array may be changed afterwards. Nothing timed after `t` is used. `predictor`
 * is the loaded model or stack behind `past`; cached forecasts belong to it.
 */
export function pastResiduals(
  predictor: object,
  rows: readonly ForecastReading[],
  meals: readonly ForecastMeal[],
  t: number,
  history: number,
  past: PastForecast,
  usable: (mgdl: number) => boolean,
): Map<number, Residual[]> {
  let done = cache.get(predictor);
  if (!done) cache.set(predictor, (done = new Map()));
  const residuals = new Map<number, Residual[]>(HORIZONS.map((h) => [h, []]));
  const part = block(t);
  const oldest = t - CALIB_WINDOW - Math.max(...HORIZONS) * MIN - MATCH;
  let slot = -1;
  for (let i = lowerBound(rows, oldest - SPACING); i < rows.length && rows[i]!.ts < t; i++) {
    const { ts: p, mgdl } = rows[i]!;
    const here = Math.floor(p / SPACING);
    if (here === slot) continue;
    slot = here;
    if (p < oldest || block(p) !== part || !usable(mgdl)) continue;

    const answers: { minutes: number; actual: ForecastReading }[] = [];
    for (const minutes of HORIZONS) {
      const x = p + minutes * MIN;
      let best: ForecastReading | undefined; // on a tie the earlier reading wins
      for (let j = Math.max(i + 1, lowerBound(rows, x - MATCH)); j < rows.length; j++) {
        const r = rows[j]!;
        if (r.ts > t || r.ts > x + MATCH) break;
        if (!best || Math.abs(r.ts - x) < Math.abs(best.ts - x)) best = r;
      }
      if (best && best.ts > t - CALIB_WINDOW && usable(best.mgdl)) answers.push({ minutes, actual: best });
    }
    if (!answers.length) continue;

    let entry = done.get(p);
    if (entry?.checked !== rows) {
      const seen = rows.slice(lowerBound(rows, p - history), i + 1);
      const eaten = meals.filter((m) => m.ts >= p - history && m.ts <= p);
      const inputs = `${seen.map((r) => `${r.ts}:${r.mgdl}`)}|${eaten.map((m) => `${m.ts}:${m.carbs}`)}`;
      if (entry?.inputs === inputs) entry.checked = rows;
      else {
        entry = { inputs, checked: rows, points: past(seen, eaten, p) };
        done.set(p, entry);
        if (done.size > MAX_CACHED) done.delete(done.keys().next().value!);
      }
    }
    for (const { minutes, actual } of answers) {
      const point = entry.points?.get(minutes);
      if (point !== undefined) residuals.get(minutes)!.push({ origin: p, known: actual.ts, value: actual.mgdl - point });
    }
  }
  return residuals;
}
