// Pure helpers for the forecast on the daily view (no DOM, so they can be tested).

const MIN = 60_000;
const NO_MODEL = "伺服器沒有可用的預測模型";
const PAST = 180 * MIN; // history shown in the zoomed chart

/**
 * What to show for an /api/forecast answer: null (nothing, e.g. no model files),
 * { reason, t } when there is no forecast, otherwise the headline and chart layers.
 */
export function forecastView(f) {
  if (!f || f.reason === NO_MODEL) return null;
  const last = f.readings[f.readings.length - 1];
  const horizons = f.forecast?.horizons ?? [];
  if (!horizons.length || !last) return { reason: f.reason ?? "目前沒有預測", t: f.t };
  const at = (h) => f.t + h.minutes * MIN;
  const end = at(horizons[horizons.length - 1]);
  return {
    reason: null,
    t: f.t,
    mgdl: last.mgdl,
    trend: f.forecast.trend,
    head: horizons.find((h) => h.minutes === 30) ?? horizons[0],
    line: [{ x: f.t, y: last.mgdl }, ...horizons.map((h) => ({ x: at(h), y: h.point }))],
    fan: [{ x: f.t, low: last.mgdl, high: last.mgdl }, ...horizons.map((h) => ({ x: at(h), low: h.low, high: h.high }))],
    past: f.readings,
    window: [f.t - PAST, end + 5 * MIN],
    end: end + 5 * MIN,
  };
}

/** The day's readings plus the model's recent history (which may start before midnight). */
export function mergeReadings(day, recent) {
  const byTs = new Map([...recent, ...day].map((r) => [r.ts, r]));
  return [...byTs.values()].sort((a, b) => a.ts - b.ts);
}
