// Forecast from the user's own readings and meals, in the same shape as the
// demo replay. Nothing is written to the database.

import { CALIB_WINDOW, SPACING, offsetFrom, pastResiduals } from "./calibrate.ts";
import type { Store } from "./db.ts";
import { HORIZONS, buildFeatures, evaluate, type ForecastMeal, type ForecastReading, type Model } from "./forecast.ts";
import { libreForecast, type Libre, type LibreHorizon } from "./libre.ts";
import { mealForecast, type MealModel } from "./mealmodel.ts";
import { STACK_HORIZON, combine, type Stack } from "./stack.ts";
import { toMinute } from "./time.ts";

const MIN = 60_000;
const WINDOW = 12 * 60 * MIN; // history read by the model
const SHOWN = 180 * MIN; // history returned to the page
const AHEAD = 120 * MIN; // later readings returned when looking back
const STALE_AFTER = 30 * MIN;
const MIN_COVERAGE = 0.5;
const CLOCK_SLACK = 5 * MIN; // a phone's clock may run ahead of the server's
const REVIEW_AHEAD = 30; // minutes: the forecast that is compared with what happened
const MATCH = 7.5 * MIN; // how far the compared reading may be from the forecast time
const FUTURE = 10 * MIN; // a synced reading further ahead than this means the times are wrong
const HOUR = 60 * MIN;
// How far before an origin the past errors of the correction need readings and meals.
const LOOKBACK = CALIB_WINDOW + WINDOW + 2 * HOUR;
// The sensor measures 40 to 500 mg/dL; a value at either end only says "beyond this".
const SENSOR_LOW = 40;
const SENSOR_HIGH = 500;
// Grams assumed for a logged meal without carbs. Offline, with held-out subjects,
// a flat 30 g had a smaller error after meals than 0 g.
const UNKNOWN_CARBS = 30;

const saturated = (mgdl: number) => mgdl <= SENSOR_LOW || mgdl >= SENSOR_HIGH;

/**
 * Why synced times cannot be trusted, or null. Readings ahead of the clock mean
 * the timestamps were read in the wrong zone, so earlier ones are shifted too.
 * CSV rows are converted with the browser's zone and are not judged here.
 */
function timeProblem(store: Store, now: number): string | null {
  const ahead = (store.latestSynced()?.ts ?? now) - now;
  if (ahead <= FUTURE) return null;
  const amount = ahead < 50 * MIN ? ` ${Math.round(ahead / MIN)} 分鐘` : `約 ${Math.round(ahead / HOUR)} 小時`;
  return `讀值時間比現在晚${amount}，時間可能解析錯誤，不顯示預測`;
}

/** Added to the stale reason when the age is close to whole hours, as a zone error would be. */
function offsetHint(age: number): string {
  const hours = Math.round(age / HOUR);
  return hours >= 1 && Math.abs(age - hours * HOUR) < 8 * MIN
    ? `（約 ${hours} 小時前，可能是感測器斷線或時間偏移）`
    : "";
}

export interface Models {
  model: Model | null; // null: this server cannot evaluate the model kind
  mealModel: MealModel | null;
  stack?: Stack | null; // replaces the 30-minute output of `model` outside the post-meal model
  libre?: Libre | null; // sensor correction on top of `stack`; ignored without it
}

/**
 * The post-meal model while it applies, otherwise the base model, at 30 minutes the stack if given,
 * then the correction layer at the horizons it is used for.
 */
export function predict(
  model: Model,
  mealModel: MealModel | null,
  readings: readonly ForecastReading[],
  meals: readonly ForecastMeal[],
  t: number,
  stack?: Stack | null,
  libre?: Libre | null,
) {
  const after = mealModel ? mealForecast(mealModel, model, readings, meals, t) : null;
  if (after) return { kind: "meal" as const, ...after };
  const made = evaluate(model, readings, meals, t);
  if (!made) return null;
  const { features, network, changes, forecast: b } = made;
  const stacked = stack ? combine(stack, network, features) : null;
  const { now } = features;
  const layer = stacked && libre ? libreForecast(libre, features, stacked, changes) : null;
  // The trend and the interval shown on the daily view are those of 30 minutes.
  const estimate = !!layer && libre!.use[STACK_HORIZON];
  return {
    kind: "base" as const,
    trend: estimate ? layer!.trend : (stacked?.trend ?? b.trend),
    horizons: HORIZONS.map((minutes, h) => {
      if (layer && libre!.use[minutes as LibreHorizon]) {
        const { point, low, high } = layer.horizons[minutes as LibreHorizon];
        return { minutes, point: now + point, low: now + low, high: now + high };
      }
      return stacked && minutes === STACK_HORIZON
        ? { minutes, point: now + stacked.change, low: now + stacked.low, high: now + stacked.high }
        : { minutes, point: b.point[h]!, low: b.low[h]!, high: b.high[h]! };
    }).sort((a, c) => a.minutes - c.minutes),
    ...(estimate && { estimate: true }), // the interval is not a calibrated 80% one
  };
}

const NO_MODELS: Models = { model: null, mealModel: null };

export interface PersonalOptions {
  at?: number; // look back: answer as of this UTC time; default now
  typed?: ForecastMeal | null; // a meal being tried out, not stored
  preferMeal?: boolean; // false: base model only
  calibrate?: boolean; // false: without the personal error correction
}

/**
 * The forecast at the origin `t`, from the readings of the 12 hours up to `t` and
 * the given meals (those after `t` count as eaten at `t`). All times are UTC ms.
 */
function forecastAt(
  { model, mealModel, stack, libre }: Models,
  history: readonly ForecastReading[],
  eaten: readonly ForecastMeal[],
  t: number,
  preferMeal: boolean,
) {
  // The models read time of day from the UTC fields, so shift to the server's
  // wall-clock time. One offset for all values keeps the intervals unchanged.
  const shift = -new Date(t).getTimezoneOffset() * MIN;
  const readings = history.map((r) => ({ ts: r.ts + shift, mgdl: r.mgdl }));
  const features = buildFeatures(readings, [], t + shift);
  // Share of the past 12 hours with a reading.
  const coverage = features ? features.sequence.filter((step) => step[1]).length / features.sequence.length : null;
  const usable = !!model && !!features && coverage! >= MIN_COVERAGE;
  const run = (meals: readonly ForecastMeal[]) =>
    usable
      ? predict(
          model!,
          preferMeal ? mealModel : null,
          readings,
          meals.map((m) => ({ ts: Math.min(m.ts, t) + shift, carbs: m.carbs ?? UNKNOWN_CARBS })),
          t + shift,
          stack,
          libre,
        )
      : null;
  return { coverage, forecast: run(eaten), run };
}

/**
 * The personal error correction for forecasts made at `t`: a trend-model forecast
 * and its interval move by the user's own past errors; the post-meal model's
 * output is returned as it is. `rows` and `meals` reach LOOKBACK before `t`.
 */
function calibrator(models: Models, rows: readonly ForecastReading[], meals: readonly ForecastMeal[], t: number) {
  // Past errors are those of the same predictor that is being corrected.
  const uncorrected: Models = { ...models, mealModel: null };
  const layer = models.stack ? models.libre : null;
  let offsets: Map<number, number> | undefined;
  return (made: ReturnType<typeof predict>): ReturnType<typeof predict> => {
    if (made?.kind !== "base") return made;
    offsets ??= new Map(
      [
        ...pastResiduals(
          layer ?? models.stack ?? models.model!,
          rows,
          meals,
          t,
          WINDOW,
          (history, eaten, p) => {
            const at = forecastAt(uncorrected, history, eaten, p, false).forecast;
            return at && new Map(at.horizons.map((h) => [h.minutes, h.point]));
          },
          (mgdl) => !saturated(mgdl),
        ),
      ].map(([minutes, residuals]) => [minutes, offsetFrom(residuals, t)]),
    );
    return {
      ...made,
      horizons: made.horizons.map((h) => {
        const minutes = h.minutes as LibreHorizon;
        const off = layer?.use[minutes] && !layer.personalCalibration[minutes];
        const by = off ? 0 : (offsets!.get(h.minutes) ?? 0);
        return { minutes: h.minutes, point: h.point + by, low: h.low + by, high: h.high + by };
      }),
    };
  };
}

/**
 * The origin `t` is the latest reading at or before `at`. All times are UTC ms.
 * Meals eaten after `t` but by `at` count as eaten at `t`.
 */
export function personalForecast(store: Store, models: Models | null, options: PersonalOptions = {}) {
  const now = Date.now();
  // Reading keys are rounded to the minute, so the newest may be up to 30 s ahead.
  const at = options.at ?? Math.max(now, toMinute(now));
  const asked = options.typed;
  const typed =
    asked && asked.ts > at - SHOWN && asked.ts <= at + CLOCK_SLACK && asked.carbs !== null && asked.carbs >= 0 && asked.carbs <= 500
      ? asked
      : null;

  const t = store.latestReading(at)?.ts ?? null;
  const end = t ?? at;
  const history = store.readings(end - WINDOW, end).map(({ ts, mgdl }) => ({ ts, mgdl }));
  // Live, a meal just saved from a phone with a fast clock counts too.
  const until = options.at === undefined ? at + CLOCK_SLACK : at;
  const eaten = store.meals(end - WINDOW, until).map(({ ts, carbs }) => ({ ts, carbs }));
  const state = {
    t,
    next: t === null ? null : (store.nextReading(t)?.ts ?? null),
    readings: history.filter((r) => r.ts >= end - SHOWN),
    meals: eaten.filter((m) => m.ts >= end - SHOWN),
    typed,
    forecast: null as ReturnType<typeof predict>,
    without: null as ReturnType<typeof predict>,
    actual: t === null ? [] : store.readings(t + 1, t + AHEAD).map(({ ts, mgdl }) => ({ ts, mgdl })),
    reason: null as string | null,
    coverage: null as number | null, // share of the past 12 hours with a reading
  };
  const none = (reason: string) => ({ ...state, reason });

  const here = t === null ? null : forecastAt(models ?? NO_MODELS, history, eaten, t, options.preferMeal !== false);
  state.coverage = here?.coverage ?? null; // reported even without a model

  if (!models?.model) return none("伺服器沒有可用的預測模型");
  const wrongTime = timeProblem(store, now);
  // No `t`: the latest reading up to now is not the latest one there is.
  if (wrongTime) return { ...none(wrongTime), t: null, next: null, actual: [] };
  if (t === null) return none("還沒有血糖讀值");
  if (at - t > STALE_AFTER) {
    return none(`最新讀值已超過 30 分鐘，不顯示預測${options.at === undefined ? offsetHint(at - t) : ""}`);
  }
  const last = history[history.length - 1]!.mgdl;
  if (saturated(last)) {
    const end = last <= SENSOR_LOW ? `下限（${SENSOR_LOW}` : `上限（${SENSOR_HIGH}`;
    return none(`最新讀值已到感測器量測${end} mg/dL），實際值不明，不顯示預測`);
  }
  if (state.coverage === null || state.coverage < MIN_COVERAGE) {
    const percent = Math.floor((state.coverage ?? 0) * 100);
    return none(`特徵不足：過去 12 小時只有 ${percent}% 的時段有讀值，未達一半`);
  }

  const run = here!.run;
  const correct =
    options.calibrate === false
      ? (made: ReturnType<typeof predict>) => made
      : calibrator(
          models,
          store.readings(t - LOOKBACK, t),
          store.meals(t - LOOKBACK, t),
          t,
        );
  state.forecast = correct(typed ? run([...eaten, typed]) : here!.forecast);
  // Compared with a 0 g meal at the same time, so both curves come from the same model.
  state.without = typed ? correct(run([...eaten, { ts: typed.ts, carbs: 0 }])) : null;
  return state;
}

export interface ReviewPoint {
  t: number; // forecast origin: a reading time in the asked range, UTC ms
  x: number; // the forecast time, t + 30 minutes
  mgdl: number; // reading at t (the "no change" guess)
  point: number;
  low: number; // 80% interval
  high: number;
  actual: number | null; // nearest reading within 7.5 minutes of x
}

/**
 * The 30-minute forecast recomputed after the fact for one reading per 15 minutes
 * in [from, to] (UTC ms), so dense data does not stall the server; each from only
 * the readings and meals timed at or before it. A meal logged later with an earlier
 * time is included. Trend-model points carry the personal error correction as of t.
 * Errors are over the points that have an actual reading; `inside` is the share of those within the interval.
 */
export function reviewForecast(
  store: Store,
  models: Models | null,
  from: number,
  to: number,
  options: { preferMeal?: boolean; calibrate?: boolean } = {},
) {
  const rows = store.readings(from - LOOKBACK, to + REVIEW_AHEAD * MIN + MATCH).map(({ ts, mgdl }) => ({ ts, mgdl }));
  const meals = store.meals(from - LOOKBACK, to).map(({ ts, carbs }) => ({ ts, carbs }));
  const wrongTime = models?.model ? timeProblem(store, Date.now()) : null;
  const points: ReviewPoint[] = [];
  let origins = 0;
  let start = 0; // first row inside the model's window
  let slot = -1;
  let estimate = false; // some point is from the correction layer
  for (let i = 0; i < rows.length && rows[i]!.ts <= to; i++) {
    const { ts: t, mgdl } = rows[i]!;
    if (t < from) continue;
    origins++;
    if (Math.floor(t / SPACING) === slot) continue;
    slot = Math.floor(t / SPACING);
    if (!models?.model || wrongTime || saturated(mgdl)) continue;
    while (rows[start]!.ts < t - WINDOW) start++;
    const eaten = meals.filter((m) => m.ts >= t - WINDOW && m.ts <= t);
    let made = forecastAt(models, rows.slice(start, i + 1), eaten, t, options.preferMeal !== false).forecast;
    if (options.calibrate !== false) made = calibrator(models, rows, meals, t)(made);
    const head = made?.horizons.find((h) => h.minutes === REVIEW_AHEAD);
    if (!head) continue;
    if (made!.kind === "base" && made!.estimate) estimate = true;
    const x = t + REVIEW_AHEAD * MIN;
    let best: ForecastReading | undefined; // on a tie the earlier reading wins
    for (let j = i + 1; j < rows.length && rows[j]!.ts <= x + MATCH; j++) {
      const gap = Math.abs(rows[j]!.ts - x);
      if (gap <= MATCH && (!best || gap < Math.abs(best.ts - x))) best = rows[j];
    }
    points.push({ t, x, mgdl, point: head.point, low: head.low, high: head.high, actual: best?.mgdl ?? null });
  }

  const compared = points.filter((p) => p.actual !== null);
  const mean = (value: (p: ReviewPoint) => number) =>
    compared.length ? compared.reduce((sum, p) => sum + value(p), 0) / compared.length : null;
  return {
    reason: models?.model ? wrongTime : "伺服器沒有可用的預測模型",
    minutes: REVIEW_AHEAD,
    origins, // readings in the range, with or without a forecast
    count: compared.length,
    mae: mean((p) => Math.abs(p.point - p.actual!)),
    holdMae: mean((p) => Math.abs(p.mgdl - p.actual!)),
    inside: mean((p) => (p.actual! >= p.low && p.actual! <= p.high ? 1 : 0)),
    points,
    ...(estimate && { estimate: true }),
  };
}
