import { describe, expect, test } from "bun:test";
import { join } from "node:path";
const path: string = "../public/forecast-view.js"; // plain browser module, no types
const { isNearNow, tryView } = await import(path);
import { openDb, Store } from "../src/db.ts";
import { toMinute } from "../src/time.ts";
import { start } from "./serve.ts";

const MIN = 60_000;
const FIXTURES = join(import.meta.dir, "fixtures");

const hs = (...pairs: [number, number][]) => ({ horizons: pairs.map(([minutes, point]) => ({ minutes, point })) });
const answer = {
  t: 1000 * MIN,
  reason: null,
  typed: { ts: 1000 * MIN, carbs: 60 },
  readings: [{ ts: 1000 * MIN, mgdl: 100.4 }],
  forecast: hs([15, 110], [30, 130], [60, 160.6], [120, 140]),
  without: hs([15, 101], [30, 103], [60, 104.4]),
};

describe("tryView", () => {
  test("rise to the highest forecast point, against not eating", () => {
    expect(tryView(answer)).toMatchObject({
      reason: null, mgdl: 100, peak: 161, rise: 61, minutes: 60, extra: 57, reach: 120,
    });
    expect(tryView(answer)!.line).toHaveLength(5);
    expect(tryView(answer)!.without).toHaveLength(4);
  });

  test("no forecast, no typed meal, no model", () => {
    expect(tryView({ ...answer, forecast: null, without: null, reason: "特徵不足" })).toEqual({ reason: "特徵不足" });
    expect(tryView({ ...answer, typed: null, without: null })).toEqual({ reason: "目前無法試算" });
    expect(tryView({ ...answer, reason: "伺服器沒有可用的預測模型" })).toBeNull();
    expect(tryView(null)).toBeNull();
  });

  test("only meals around now", () => {
    const now = 1000 * MIN;
    expect([-16, -15, 0, 5, 6].map((m) => isNearNow(now + m * MIN, now))).toEqual([false, true, true, true, false]);
  });
});

test("estimating and trying out a meal stores nothing", async () => {
  const server = await start(FIXTURES, {
    env: { LLU_MOCK: "0", LLU_EMAIL: "", LLU_PASSWORD: "" },
    seed: (dir) => {
      const db = openDb(join(dir, "eat_wat.sqlite"));
      const store = new Store(db);
      const t = toMinute(Date.now());
      store.upsertReadings(Array.from({ length: 48 }, (_, k) => ({ ts: t - k * 15 * MIN, mgdl: 100, source: "graph", trend: null })));
      store.addMeal({ ts: t - 300 * MIN, carbs: 30, title: "飯", kind: "", note: "", photo: null });
      db.close(true); // close() alone would release the file only at garbage collection
    },
  });
  try {
    const count = async () => (await (await server.get(`/api/meals?from=0&to=${Date.now() + 1440 * MIN}`)).json() as unknown[]).length;
    expect(await count()).toBe(1);
    const food = await (await server.get(`/api/food?text=${encodeURIComponent("便當加半糖珍奶")}`)).json() as { total: number };
    expect(food.total).toBe(146);
    const tried = await (await server.get(`/api/forecast?eat=${Date.now()}&carbs=${food.total}`)).json();
    expect(tryView(tried)!.reason).toBeNull();
    expect(await count()).toBe(1);
    expect(tried.without.kind).toBe(tried.forecast.kind);
    const nothing = await (await server.get(`/api/forecast?eat=${Date.now()}&carbs=0`)).json();
    expect(nothing.without.kind).toBe(nothing.forecast.kind);
    expect(Math.abs(tryView(nothing)!.extra)).toBeLessThanOrEqual(2);
  } finally {
    await server.stop();
  }
});
