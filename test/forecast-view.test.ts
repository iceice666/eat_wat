import { expect, test } from "bun:test";
import { start } from "./serve.ts";

const path: string = "../public/forecast-view.js"; // plain browser module, no types
const { forecastView, mergeReadings, reviewView } = await import(path);

const MIN = 60_000;
const t = Date.UTC(2026, 0, 1, 12);
const answer = {
  t,
  readings: [{ ts: t - 15 * MIN, mgdl: 110 }, { ts: t, mgdl: 120 }],
  reason: null,
  forecast: {
    trend: "rising",
    horizons: [15, 30, 60].map((minutes) => ({ minutes, point: 120 + minutes, low: 100, high: 200 })),
  },
};

test("headline is the 30-minute value; line and interval start at the latest reading", () => {
  const view = forecastView(answer);
  expect(view.head).toMatchObject({ minutes: 30, point: 150 });
  expect(view.mgdl).toBe(120);
  expect(view.line[0]).toEqual({ x: t, y: 120 });
  expect(view.line.at(-1)).toEqual({ x: t + 60 * MIN, y: 180 });
  expect(view.fan[0]).toEqual({ x: t, low: 120, high: 120 });
  expect(view.window).toEqual([t - 180 * MIN, t + 65 * MIN]);
});

test("no forecast shows the server's reason", () => {
  const reason = "最新讀值已超過 30 分鐘，不顯示預測";
  expect(forecastView({ ...answer, forecast: null, reason })).toEqual({ reason, t });
});

test("nothing is shown without a model or an answer", () => {
  expect(forecastView(null)).toBeNull();
  expect(forecastView({ ...answer, forecast: null, reason: "伺服器沒有可用的預測模型" })).toBeNull();
});

test("history before midnight is merged into the day's readings once", () => {
  const day = [{ ts: 2, mgdl: 2 }, { ts: 3, mgdl: 3 }];
  expect(mergeReadings(day, [{ ts: 1, mgdl: 1 }, { ts: 2, mgdl: 2 }]).map((r: { ts: number }) => r.ts)).toEqual([1, 2, 3]);
});

test("a server without model files answers so that the daily view stays as before, and serves the module", async () => {
  const server = await start("no-such-model-dir");
  try {
    expect(forecastView(await (await server.get("/api/forecast")).json())).toBeNull();
    const script = await server.get("/forecast-view.js");
    expect(script.headers.get("content-type")).toStartWith("text/javascript");
  } finally {
    await server.stop();
  }
});

test("look-back: errors to one decimal, difference from no change, and nothing to compare", () => {
  const point = { t, x: t + 30 * MIN, mgdl: 100, point: 110, low: 90, high: 130, actual: 112 };
  const review = { reason: null, origins: 3, count: 1, mae: 9.96, holdMae: 12.04, inside: 0.806, points: [point] };
  expect(reviewView(review)).toMatchObject({ reason: null, mae: 10, hold: 12, better: 2, inside: 81, count: 1 });
  expect(reviewView(review).line).toEqual([{ x: point.x, y: 110, low: 90, high: 130 }]);
  expect(reviewView({ ...review, mae: 14 }).better).toBe(-2);
  expect(reviewView({ ...review, count: 0 }).reason).toContain("30 分鐘後");
  expect(reviewView({ ...review, count: 0, points: [] }).reason).toContain("12 小時");
  expect(reviewView({ ...review, count: 0, reason: "最新讀值已超過 30 分鐘" })).toEqual({ reason: "最新讀值已超過 30 分鐘" });
  expect(reviewView({ ...review, origins: 0 })).toBeNull();
  expect(reviewView({ ...review, reason: "伺服器沒有可用的預測模型" })).toBeNull();
  expect(reviewView(null)).toBeNull();
});
