// Forecast from the user's own readings and meals, in the same shape as the
// demo replay. Nothing is written to the database.

import type { Store } from "./db.ts";
import { HORIZONS, buildFeatures, forecast, type ForecastMeal, type ForecastReading, type Model } from "./forecast.ts";
import { mealForecast, type MealModel } from "./mealmodel.ts";
import { toMinute } from "./time.ts";

const MIN = 60_000;
const WINDOW = 12 * 60 * MIN; // history read by the model
const SHOWN = 180 * MIN; // history returned to the page
const AHEAD = 120 * MIN; // later readings returned when looking back
const STALE_AFTER = 30 * MIN;
const MIN_COVERAGE = 0.5;
const CLOCK_SLACK = 5 * MIN; // a phone's clock may run ahead of the server's

export interface Models {
  model: Model | null; // null: this server cannot evaluate the model kind
  mealModel: MealModel | null;
}

/** The post-meal model while it applies, otherwise the base model. */
export function predict(
  model: Model,
  mealModel: MealModel | null,
  readings: readonly ForecastReading[],
  meals: readonly ForecastMeal[],
  t: number,
) {
  const after = mealModel ? mealForecast(mealModel, model, readings, meals, t) : null;
  if (after) return { kind: "meal" as const, ...after };
  const b = forecast(model, readings, meals, t);
  return b && {
    kind: "base" as const,
    trend: b.trend,
    horizons: HORIZONS.map((minutes, h) => ({ minutes, point: b.point[h]!, low: b.low[h]!, high: b.high[h]! }))
      .sort((a, c) => a.minutes - c.minutes),
  };
}

export interface PersonalOptions {
  at?: number; // look back: answer as of this UTC time; default now
  typed?: ForecastMeal | null; // a meal being tried out, not stored
  preferMeal?: boolean; // false: base model only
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
  const eaten = store.meals(end - WINDOW, at).map(({ ts, carbs }) => ({ ts, carbs }));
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

  // The models read time of day from the UTC fields, so shift to the server's
  // wall-clock time. One offset for all values keeps the intervals unchanged.
  const shift = t === null ? 0 : -new Date(t).getTimezoneOffset() * MIN;
  const readings = history.map((r) => ({ ts: r.ts + shift, mgdl: r.mgdl }));
  const features = t === null ? null : buildFeatures(readings, [], t + shift);
  if (features) state.coverage = features.sequence.filter((step) => step[1]).length / features.sequence.length;

  if (!models?.model) return none("伺服器沒有可用的預測模型");
  if (t === null) return none("還沒有血糖讀值");
  if (at - t > STALE_AFTER) return none("最新讀值已超過 30 分鐘，不顯示預測");
  if (!features || state.coverage! < MIN_COVERAGE) {
    const percent = Math.floor((state.coverage ?? 0) * 100);
    return none(`特徵不足：過去 12 小時只有 ${percent}% 的時段有讀值，未達一半`);
  }

  const { model, mealModel } = models;
  const run = (meals: ForecastMeal[]) =>
    predict(
      model,
      options.preferMeal === false ? null : mealModel,
      readings,
      meals.map((m) => ({ ts: Math.min(m.ts, t) + shift, carbs: m.carbs })),
      t + shift,
    );
  state.forecast = run(typed ? [...eaten, typed] : eaten);
  // Compared with a 0 g meal at the same time, so both curves come from the same model.
  state.without = typed ? run([...eaten, { ts: typed.ts, carbs: 0 }]) : null;
  return state;
}
