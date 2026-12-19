// Run under both TZ=Asia/Taipei and TZ=UTC: stored times are UTC, the model
// reads the server's wall clock.

import { describe, expect, test } from "bun:test";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { openDb, Store } from "../src/db.ts";
import { forecast, loadModel } from "../src/forecast.ts";
import type { MealModel } from "../src/mealmodel.ts";
import { personalForecast, type Models } from "../src/personal.ts";
import { toMinute } from "../src/time.ts";
import { start } from "./serve.ts";

const MIN = 60_000;
const FIXTURES = join(import.meta.dir, "fixtures");
const read = (name: string) => JSON.parse(readFileSync(join(FIXTURES, name), "utf8"));
const replay = read("replay.json") as { readings: [number, number][]; meals: [number, number][] };
const model = loadModel(read("model.json"));
const base: Models = { model, mealModel: null };

// A constant change per horizon, so the meal model's answer is easy to tell apart.
const mealModel: MealModel = {
  features: 20,
  gain: 1,
  horizons: [15, 30, 60, 120].map((minutes) => ({ minutes, base: minutes, low: -10, high: 10, trees: [] })),
};

/** The UTC instant at which the server's wall clock shows `wall` (encoded as UTC). */
function utc(wall: number): number {
  const d = new Date(wall);
  return new Date(
    d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate(),
    d.getUTCHours(), d.getUTCMinutes(), d.getUTCSeconds(), d.getUTCMilliseconds(),
  ).getTime();
}

const row = (ts: number, mgdl: number) => ({ ts, mgdl, source: "graph", trend: null });
const meal = (ts: number, carbs: number | null) => ({ ts, carbs, title: "飯", kind: "", note: "", photo: null });

function empty() {
  return new Store(openDb(":memory:"));
}

/** `count` readings, 15 minutes apart, ending at `t`. */
function steps(t: number, count: number) {
  const store = empty();
  store.upsertReadings(Array.from({ length: count }, (_, k) => row(t - k * 15 * MIN, 100 + (k % 5))));
  return store;
}

const T = utc(Date.UTC(2026, 0, 10, 18, 30));

/** The synthetic recording, stored as UTC, up to and including index `upTo`. */
function recorded(upTo = replay.readings.length - 1) {
  const store = empty();
  const end = replay.readings[upTo]![0];
  store.upsertReadings(replay.readings.slice(0, upTo + 1).map(([ts, mgdl]) => row(utc(ts), mgdl)));
  for (const [ts, carbs] of replay.meals) if (ts <= end) store.addMeal(meal(utc(ts), carbs));
  return store;
}

function expectSameAsReplay(index: number) {
  const [wall] = replay.readings[index]!;
  const at = utc(wall);
  const result = personalForecast(recorded(), base, { at });
  const expected = forecast(
    model,
    replay.readings.map(([ts, mgdl]) => ({ ts, mgdl })),
    replay.meals.map(([ts, carbs]) => ({ ts, carbs })),
    wall,
  )!;
  expect(result.reason).toBeNull();
  expect(result.t).toBe(at);
  expect(result.forecast!.kind).toBe("base");
  expect(result.forecast!.trend).toBe(expected.trend);
  expect(result.forecast!.horizons.map((h) => h.minutes)).toEqual([15, 30, 60]);
  expect(result.forecast!.horizons[1]!.point).toBeCloseTo(expected.point[0]!, 6); // 30 min is first in model order
  expect(result.forecast!.horizons[0]!.low).toBeCloseTo(expected.low[1]!, 6);
  expect(result.forecast!.horizons[2]!.high).toBeCloseTo(expected.high[2]!, 6);
}

describe("personalForecast", () => {
  test("uses the server's wall clock and returns UTC times", () => {
    for (const index of [200, 300, 400]) expectSameAsReplay(index);
    const at = utc(replay.readings[400]![0]);
    const result = personalForecast(recorded(), base, { at });
    expect(result.readings.at(-1)!.ts).toBe(at);
    expect(result.readings.every((r) => r.ts >= at - 180 * MIN && r.ts <= at)).toBe(true);
    expect(result.next).toBe(utc(replay.readings[401]![0]));
    expect(result.actual.length).toBeGreaterThan(0);
    expect(result.actual.every((r) => r.ts > at && r.ts <= at + 120 * MIN)).toBe(true);
    expect(result.coverage).toBeGreaterThanOrEqual(0.5);
  });

  test("converts in a zone away from UTC", () => {
    const zone = process.env.TZ;
    try {
      process.env.TZ = "Asia/Taipei";
      expect(utc(Date.UTC(2026, 0, 1, 8))).toBe(Date.UTC(2026, 0, 1, 0));
      expectSameAsReplay(400);
    } finally {
      process.env.TZ = zone ?? "UTC";
    }
  });

  test("no model", () => {
    for (const models of [null, { model: null, mealModel: null }]) {
      const result = personalForecast(steps(T, 48), models, { at: T });
      expect(result.forecast).toBeNull();
      expect(result.reason).toContain("模型");
      expect(result.t).toBe(T);
      expect(result.readings.length).toBeGreaterThan(0);
    }
  });

  test("no reading", () => {
    const result = personalForecast(empty(), base, { at: T });
    expect(result).toMatchObject({ t: null, forecast: null, coverage: null, readings: [], actual: [], next: null });
    expect(result.reason).toContain("沒有血糖讀值");
  });

  test("latest reading older than 30 minutes", () => {
    const store = steps(T, 48);
    expect(personalForecast(store, base, { at: T + 30 * MIN }).forecast).not.toBeNull();
    const stale = personalForecast(store, base, { at: T + 30 * MIN + 1 });
    expect(stale.forecast).toBeNull();
    expect(stale.reason).toContain("超過 30 分鐘");
    expect(stale.t).toBe(T);
  });

  test("less than half of the past 12 hours covered", () => {
    const half = personalForecast(steps(T, 24), base, { at: T });
    expect(half.coverage).toBe(0.5);
    expect(half.forecast).not.toBeNull();
    const less = personalForecast(steps(T, 23), base, { at: T });
    expect(less.coverage).toBeCloseTo(23 / 48, 12);
    expect(less.forecast).toBeNull();
    expect(less.reason).toContain("47%");
  });

  test("nothing after the asked time is used", () => {
    const at = utc(replay.readings[400]![0]) + MIN;
    const models = { model, mealModel };
    const cut = personalForecast(recorded(400), models, { at });
    const store = recorded(400);
    store.upsertReadings([row(at + 1, 400), row(at + 5 * MIN, 40)]);
    store.addMeal(meal(at + 1, 500));
    const noisy = personalForecast(store, models, { at });
    expect(noisy.t).toBe(cut.t);
    expect(noisy.forecast).toEqual(cut.forecast);
    expect(noisy.coverage).toBe(cut.coverage);
    expect(noisy.readings).toEqual(cut.readings);
    expect(noisy.meals).toEqual(cut.meals);
  });

  test("a meal logged after the latest reading counts at that reading", () => {
    const later = steps(T, 48);
    later.addMeal(meal(T + 4 * MIN, 60));
    const onTime = steps(T, 48);
    onTime.addMeal(meal(T, 60));
    for (const models of [base, { model, mealModel }]) {
      const result = personalForecast(later, models, { at: T + 5 * MIN });
      expect(result.meals).toEqual([{ ts: T + 4 * MIN, carbs: 60 }]);
      expect(result.forecast).toEqual(personalForecast(onTime, models, { at: T + 5 * MIN }).forecast);
    }
  });

  test("the meal model applies for two hours after a meal", () => {
    const models = { model, mealModel };
    const after = (minutes: number, preferMeal?: boolean) => {
      const store = steps(T, 48);
      store.addMeal(meal(T - minutes * MIN, 45));
      return personalForecast(store, models, { at: T, preferMeal }).forecast!;
    };
    const recent = after(119);
    expect(recent.kind).toBe("meal");
    expect(recent.horizons.map((h) => h.point)).toEqual([115, 130, 160, 220]); // latest reading is 100
    expect(after(120).kind).toBe("base");
    expect(after(30, false).kind).toBe("base");
    expect(personalForecast(steps(T, 48), models, { at: T }).forecast!.kind).toBe("base");
  });

  test("a tried-out meal is shown beside the plain forecast and not stored", () => {
    const store = steps(T, 48);
    const plain = personalForecast(store, base, { at: T + 10 * MIN });
    expect(plain.without).toBeNull();
    const typed = { ts: T + 10 * MIN, carbs: 80 };
    const tried = personalForecast(store, base, { at: T + 10 * MIN, typed });
    expect(tried.typed).toEqual(typed);
    store.addMeal(meal(typed.ts, 0));
    expect(tried.without).toEqual(personalForecast(store, base, { at: T + 10 * MIN }).forecast);
    store.deleteMeal(store.meals(0, typed.ts)[0]!.id);
    const models = { model, mealModel };
    const zero = personalForecast(store, models, { at: T + 10 * MIN, typed: { ts: typed.ts, carbs: 0 } });
    expect([zero.forecast!.kind, zero.without!.kind]).toEqual(["meal", "meal"]);
    expect(zero.without).toEqual(zero.forecast);
    expect(tried.forecast!.horizons[1]!.point).not.toBe(plain.forecast!.horizons[1]!.point);
    expect(store.meals(0, T + 1440 * MIN)).toEqual([]);
    for (const bad of [{ ts: T + 16 * MIN, carbs: 80 }, { ts: T - 180 * MIN, carbs: 80 }, { ts: T, carbs: 501 }, { ts: T, carbs: NaN }]) {
      expect(personalForecast(store, base, { at: T + 10 * MIN, typed: bad }).typed).toBeNull();
    }
  });
});

describe("GET /api/forecast", () => {
  const noPolling = { LLU_MOCK: "0", LLU_EMAIL: "", LLU_PASSWORD: "" };

  test("live and look-back answers from the user's database", async () => {
    const latest = toMinute(Date.now() - 5 * MIN);
    const server = await start(FIXTURES, {
      env: noPolling,
      seed(dataDir) {
        const db = openDb(join(dataDir, "eat_wat.sqlite"));
        new Store(db).upsertReadings(Array.from({ length: 145 }, (_, k) => row(latest - k * 5 * MIN, 100 + (k % 7))));
        db.close();
      },
    });
    try {
      const live = await (await server.get("/api/forecast")).json();
      expect(live.t).toBe(latest);
      expect(live.reason).toBeNull();
      expect(live.forecast.horizons.map((h: { minutes: number }) => h.minutes)).toEqual([15, 30, 60]);

      const tried = await (await server.get(`/api/forecast?eat=${Date.now()}&carbs=80`)).json();
      expect(tried.typed.carbs).toBe(80);
      expect(tried.without).toEqual(live.forecast);

      const back = await (await server.get(`/api/forecast?t=${latest - 60 * MIN}`)).json();
      expect(back.t).toBe(latest - 60 * MIN);
      expect(back.actual.length).toBeGreaterThan(0);

      expect((await server.get("/api/forecast?t=abc")).status).toBe(400);
    } finally {
      await server.stop();
    }
  });

  test("says why when there is no model or no reading", async () => {
    for (const [dir, reason] of [[join(FIXTURES, "missing"), "模型"], [FIXTURES, "沒有血糖讀值"]] as const) {
      const server = await start(dir, { env: noPolling });
      try {
        const res = await server.get("/api/forecast");
        expect(res.status).toBe(200);
        const body = await res.json();
        expect(body.forecast).toBeNull();
        expect(body.reason).toContain(reason);
      } finally {
        await server.stop();
      }
    }
  });
});
