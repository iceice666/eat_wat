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

const NEAR_PAST = 15 * MIN;
const NEAR_AHEAD = 5 * MIN; // the server accepts no later meal

/** Whether a meal at `ts` is close enough to `now` to be tried out. */
export const isNearNow = (ts, now) => ts >= now - NEAR_PAST && ts <= now + NEAR_AHEAD;

/**
 * What a tried-out meal does, from an /api/forecast answer with `typed`: null (nothing to show),
 * { reason } when it cannot be forecast, otherwise the rise to the highest forecast point,
 * the difference from not eating, and the two curves.
 */
export function tryView(f) {
  if (!f || f.reason === NO_MODEL) return null;
  const last = f.readings[f.readings.length - 1];
  const eat = f.forecast?.horizons ?? [];
  const skip = f.without?.horizons ?? [];
  if (!f.typed || !eat.length || !skip.length || !last) return { reason: f.reason ?? "目前無法試算" };
  const top = (hs) => hs.reduce((a, b) => (b.point > a.point ? b : a));
  const curve = (hs) => [{ x: f.t, y: last.mgdl }, ...hs.map((h) => ({ x: f.t + h.minutes * MIN, y: h.point }))];
  const peak = top(eat);
  // Rounded first, so the numbers on screen add up.
  return {
    reason: null,
    t: f.t,
    mgdl: Math.round(last.mgdl),
    peak: Math.round(peak.point),
    rise: Math.round(peak.point) - Math.round(last.mgdl),
    minutes: peak.minutes,
    extra: Math.round(peak.point) - Math.round(top(skip).point),
    reach: eat[eat.length - 1].minutes,
    past: f.readings,
    line: curve(eat),
    without: curve(skip),
  };
}

/** The day's readings plus the model's recent history (which may start before midnight). */
export function mergeReadings(day, recent) {
  const byTs = new Map([...recent, ...day].map((r) => [r.ts, r]));
  return [...byTs.values()].sort((a, b) => a.ts - b.ts);
}
