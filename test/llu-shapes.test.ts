// What LibreLinkUp actually sends, as far as known: 15-minute history points and
// a current value off that grid, fed through the poller into the forecast.

import { describe, expect, test } from "bun:test";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { openDb, Store } from "../src/db.ts";
import { loadModel } from "../src/forecast.ts";
import { LluClient } from "../src/llu.ts";
import { personalForecast, reviewForecast, type Models } from "../src/personal.ts";
import { Poller } from "../src/poller.ts";

const MIN = 60_000;
const HOUR = 60 * MIN;
const model = loadModel(JSON.parse(readFileSync(join(import.meta.dir, "fixtures", "model.json"), "utf8")));
const models: Models = { model, mealModel: null };

type Point = [ts: number, mgdl: number];

const item = ([ts, mgdl]: Point) => ({
  FactoryTimestamp: new Date(ts).toLocaleString("en-US", { timeZone: "UTC" }).replace(",", ""),
  ValueInMgPerDl: mgdl,
});

/** Poll a fake service once and return what got stored. */
async function synced(graph: Point[], current: Point) {
  const store = new Store(openDb(":memory:"));
  const reply = (data: unknown) => new Response(JSON.stringify({ status: 0, data }));
  const client = new LluClient({
    email: "a@b.invalid",
    password: "x",
    fetch: async (url) => {
      if (url.endsWith("/llu/auth/login")) {
        return reply({ user: { id: "u" }, authTicket: { token: "t", expires: Math.floor(Date.now() / 1000) + 3600 } });
      }
      if (url.endsWith("/llu/connections")) return reply([{ patientId: "p" }]);
      if (url.endsWith("/graph")) {
        return reply({ connection: { glucoseMeasurement: item(current) }, graphData: graph.map(item) });
      }
      return reply([]);
    },
  });
  const poller = new Poller(client, store, { intervalMin: 5, log: () => {} });
  await poller.pollNow();
  poller.stop();
  expect(poller.status.lastError).toBeNull();
  return store;
}

const minute = () => Math.floor(Date.now() / MIN) * MIN;

/** 12 hours of 15-minute points and a current value 7 minutes after the last one. */
function shape(now = minute() - 2 * MIN) {
  const last = now - 7 * MIN;
  const graph = Array.from({ length: 48 }, (_, k): Point => [last - (47 - k) * 15 * MIN, 110 + (k % 6)]);
  return { graph, current: [now, 118] as Point };
}

const shifted = (hours: number) => {
  const { graph, current } = shape();
  const move = ([ts, v]: Point): Point => [ts + hours * HOUR, v];
  return synced(graph.map(move), move(current));
};

describe("LibreLinkUp data shapes", () => {
  test("15-minute history with an off-grid current value", async () => {
    const { graph, current } = shape();
    const result = personalForecast(await synced(graph, current), models);
    expect(result.reason).toBeNull();
    expect(result.t).toBe(current[0]);
    expect(result.coverage).toBe(1);
    expect(result.forecast!.horizons.every((h) => [h.point, h.low, h.high].every(Number.isFinite))).toBe(true);
  });

  test("a missing stretch: forecast while half is covered, otherwise the reason", async () => {
    const { graph, current } = shape();
    const short = personalForecast(await synced(graph.filter((_, k) => k < 30 || k >= 42), current), models);
    expect(short.reason).toBeNull();
    expect(short.coverage).toBeLessThan(1);
    const long = personalForecast(await synced(graph.filter((_, k) => k >= 30), current), models);
    expect(long.forecast).toBeNull();
    expect(long.reason).toContain("特徵不足");
  });

  test("times hours ahead: no forecast, live, looking back or in review", async () => {
    for (const hours of [1, 8]) {
      const store = await shifted(hours);
      for (const at of [undefined, Date.now() - 2 * HOUR]) {
        const result = personalForecast(store, models, { at });
        expect(result.forecast).toBeNull();
        expect(result.reason).toContain(`比現在晚約 ${hours} 小時`);
        expect(result.t).toBeNull();
      }
      const review = reviewForecast(store, models, Date.now() - 6 * HOUR, Date.now());
      expect(review.points).toEqual([]);
      expect(review.reason).toContain("比現在晚");
    }
  });

  test("times hours behind: stale, and says it may be an offset", async () => {
    const result = personalForecast(await shifted(-8), models);
    expect(result.forecast).toBeNull();
    expect(result.reason).toContain("超過 30 分鐘");
    expect(result.reason).toContain("約 8 小時前，可能是感測器斷線或時間偏移");
  });

  test("a CSV row ahead of the clock does not block the forecast", async () => {
    const { graph, current } = shape();
    const store = await synced(graph, current);
    store.insertCsvReadings([{ ts: minute() + 30 * 24 * HOUR, mgdl: 100, source: "csv", trend: null }]);
    expect(personalForecast(store, models).reason).toBeNull();
  });

  test("repeated points count once", async () => {
    const { graph, current } = shape();
    const once = await synced(graph, current);
    const doubled = await synced([...graph, ...graph, current], current);
    expect(doubled.readingStats().count).toBe(once.readingStats().count);
    // The same measurement again, stamped a minute earlier.
    const near = await synced([...graph, [current[0] - MIN, current[1]]], current);
    expect(personalForecast(near, models).forecast).toEqual(personalForecast(once, models).forecast);
  });

  test("a latest value at a sensor limit is not forecast from", async () => {
    for (const [mgdl, word] of [[40, "下限"], [39, "下限"], [500, "上限"], [501, "上限"]] as const) {
      const { graph, current } = shape();
      const store = await synced(graph, [current[0], mgdl]);
      const result = personalForecast(store, models);
      expect(result.forecast).toBeNull();
      expect(result.reason).toContain(word);
      const review = reviewForecast(store, models, current[0] - HOUR, current[0]);
      expect(review.points.some((p) => p.t === current[0])).toBe(false);
      expect(review.points.length).toBeGreaterThan(0);
    }
    for (const mgdl of [41, 499]) {
      const { graph, current } = shape();
      expect(personalForecast(await synced(graph, [current[0], mgdl]), models).reason).toBeNull();
    }
  });
});
