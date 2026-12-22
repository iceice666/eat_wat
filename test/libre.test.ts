import { afterAll, beforeAll, describe, expect, test } from "bun:test";
import { createHash } from "node:crypto";
import { copyFileSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb, Store } from "../src/db.ts";
import { evaluate, loadModel } from "../src/forecast.ts";
import { libreForecast, loadLibre } from "../src/libre.ts";
import { personalForecast, reviewForecast, type Models } from "../src/personal.ts";
import { combine, loadStack } from "../src/stack.ts";
import { toMinute } from "../src/time.ts";
import { start } from "./serve.ts";

const MIN = 60_000;
const FIXTURES = join(import.meta.dir, "fixtures");
const REAL = join(import.meta.dir, "..", "model-demo");
const sha = (data: string | Buffer) => createHash("sha256").update(data).digest("hex");
const read = (dir: string, name: string) => JSON.parse(readFileSync(join(dir, name), "utf8"));
const MODEL_SHA = sha(readFileSync(join(FIXTURES, "model.json")));
const model = loadModel(read(FIXTURES, "model.json"));

const zeros = (n: number) => Array.from({ length: n }, () => 0);
const leaf = (value: number) => ({ baseline: value, trees: [{ feature: [-1], threshold: [0], left: [-1], right: [-1], value: [0] }] });

/** A stack that answers +20 mg/dL at 30 minutes, flat. */
const stackFile = (() => {
  const constant = (width: number, intercept: number) => ({ intercept, coef: zeros(width) });
  const forest = () => leaf(0);
  return {
    version: 1,
    kind: "stack15",
    horizon: 30,
    network: { file: "model.json", sha256: MODEL_SHA },
    features: { count: 154, rounding: "fround" },
    boosting: { point: forest(), rise: forest(), fall: forest() },
    ridge: {
      mean: zeros(154),
      scale: zeros(154).map(() => 1),
      point: constant(154, 0),
      rise: constant(154, 0),
      fall: constant(154, 0),
    },
    meta: {
      inputs: [
        "network_point", "network_rise", "network_fall",
        "boosting_point", "boosting_rise", "boosting_fall",
        "ridge_point", "ridge_rise", "ridge_fall", "now_mgdl",
      ],
      mean: zeros(10),
      scale: zeros(10).map(() => 1),
      point: constant(10, 20),
      rise: constant(10, -5),
      fall: constant(10, -5),
    },
    interval: { kind: "width_g1.0", k: 0.5, min_width: 1 },
    thresholds: { rise: -1, fall: -0.5 },
  };
})();
const STACK_SHA = sha(JSON.stringify(stackFile));
const stack = loadStack(stackFile, MODEL_SHA);

const each = <T>(value: T) => ({ "15": value, "30": value, "60": value });

/** A small layer: every point is +5, the interval -10..+10 before `adj`, the trend rising. */
function libreFile() {
  return {
    version: 1,
    kind: "libre15",
    horizons: [15, 30, 60],
    model: { file: "model.json", sha256: MODEL_SHA },
    stack: { file: "stack.json", sha256: STACK_SHA },
    features: {
      count: 159,
      rounding: "fround",
      extra: ["stack30_change", "stack30_rise", "stack30_fall", "network15_change", "network60_change"],
    },
    forests: {
      point15: leaf(5), point30: leaf(5), point60: leaf(5),
      rise: leaf(1), fall: leaf(-5),
      lo15: leaf(-10), hi15: leaf(10), lo30: leaf(-10), hi30: leaf(10), lo60: leaf(-10), hi60: leaf(10),
    },
    adj: each(1),
    use: each(true),
    personal_calibration: each(true),
    thresholds: { rise: 0, fall: 0 },
    enabled: true,
  };
}
const load = (file: object) => loadLibre(file, MODEL_SHA, STACK_SHA);

const hasReal = ["model.json", "replay.json", "stack.json", "libre.json", "libre_golden.json"].every((f) =>
  existsSync(join(REAL, f)),
);

test.skipIf(!hasReal)(
  "model-demo libre golden",
  () => {
    const modelSha = sha(readFileSync(join(REAL, "model.json")));
    const real = loadModel(read(REAL, "model.json"));
    const realStack = loadStack(read(REAL, "stack.json"), modelSha);
    const libre = loadLibre(read(REAL, "libre.json"), modelSha, sha(readFileSync(join(REAL, "stack.json"))))!;
    const replay = read(REAL, "replay.json");
    const readings = (replay.readings as [number, number][]).map(([ts, mgdl]) => ({ ts, mgdl }));
    const meals = (replay.meals as [number, number][]).map(([ts, carbs]) => ({ ts, carbs }));
    const golden = read(REAL, "libre_golden.json");
    expect(golden.cases.length).toBe(50);

    let worst = 0;
    const close = (actual: number, expected: number) => (worst = Math.max(worst, Math.abs(actual - expected)));
    golden.cases.forEach((expected: any, i: number) => {
      const { features, network, changes } = evaluate(real, readings, meals, expected.t)!;
      const got = libreForecast(libre, features, combine(realStack, network, features), changes);
      // The 154 inputs are exact; the base outputs after them carry the rounding of the TS erf.
      if (i === 0) expect(got.x.slice(0, 154)).toEqual(golden.x_of_first_case.slice(0, 154));
      const { now } = features;
      close(now, expected.now);
      got.base.forEach((v, k) => close(v, expected.base[k]));
      for (const [name, value] of Object.entries(expected.forests)) close(got.raw[name as keyof typeof got.raw], value as number);
      for (const h of [15, 30, 60] as const) {
        for (const key of ["point", "low", "high"] as const) close(now + got.horizons[h][key], expected.horizons[h][key]);
      }
      expect(got.trend).toBe(expected.trend);
    });
    console.log(`libre golden: largest difference ${worst.toExponential(2)}`);
    expect(worst).toBeLessThan(0.01);
  },
  60_000,
);

test("loadLibre rejects other base files and damaged fields; switched off is null", () => {
  expect(load(libreFile())).not.toBeNull();
  expect(() => loadLibre(libreFile(), "0".repeat(64), STACK_SHA)).toThrow("model.json (sha256");
  expect(() => loadLibre(libreFile(), MODEL_SHA, "0".repeat(64))).toThrow("stack.json (sha256");
  const bad = (change: (file: any) => void, field: string) => {
    const file = libreFile();
    change(file);
    expect(() => load(file)).toThrow(field);
  };
  bad((f) => (f.kind = "stack15"), "kind");
  bad((f) => f.features.extra.reverse(), "features.extra");
  bad((f) => delete f.forests.hi60, "forests.hi60");
  bad((f) => (f.forests.rise.trees[0].feature = [159]), "tree feature");
  bad((f) => delete f.use["30"], "use.30");
  bad((f) => (f.adj["15"] = NaN), "adj.15");
  expect(load({ ...libreFile(), enabled: false })).toBeNull();
});

/** Flat 100 mg/dL every 15 minutes for four days, ending at `end` (UTC ms). */
function flat(store: Store, end: number) {
  store.upsertReadings(
    Array.from({ length: 4 * 96 }, (_, k) => ({ ts: end - k * 15 * MIN, mgdl: 100, source: "graph", trend: null })),
  );
}

describe("the layer in the user's forecasts", () => {
  const store = new Store(openDb(":memory:"));
  const end = Date.UTC(2026, 0, 10, 8, 0);
  flat(store, end);
  const base: Models = { model, mealModel: null, stack };
  const layered = (change: object = {}): Models => ({ ...base, libre: load({ ...libreFile(), ...change }) });
  const forecast = (models: Models, calibrate = false) =>
    personalForecast(store, models, { at: end, calibrate }).forecast!;

  test("replaces points, intervals and trend, and says so", () => {
    const got = forecast(layered());
    expect(got.horizons).toEqual([15, 30, 60].map((minutes) => ({ minutes, point: 105, low: 89, high: 111 })));
    expect(got.trend).toBe("rising");
    expect(got).toHaveProperty("estimate", true);
    const review = reviewForecast(store, layered(), end - 120 * MIN, end, { calibrate: false });
    expect(review.points.every((p) => p.point === 105)).toBe(true);
    expect(review).toHaveProperty("estimate", true);
    expect(reviewForecast(store, base, end - 120 * MIN, end)).not.toHaveProperty("estimate");
    const unused = layered({ use: { "15": true, "30": false, "60": true } });
    expect(reviewForecast(store, unused, end - 120 * MIN, end)).not.toHaveProperty("estimate");
    const tried = personalForecast(store, layered(), { at: end, typed: { ts: end, carbs: 60 }, calibrate: false });
    expect(tried.without!.horizons[1]!.point).toBe(105);
  });

  test("horizons not used keep the base forecast", () => {
    const before = forecast(base);
    const some = forecast(layered({ use: { "15": true, "30": false, "60": false } }));
    expect(some.horizons.slice(1)).toEqual(before.horizons.slice(1));
    expect(some.horizons[0]!.point).toBe(105);
    expect(some.trend).toBe(before.trend);
    expect(some).not.toHaveProperty("estimate");
  });

  test("without the layer, or without the stack, the answer is the base one", () => {
    expect(forecast({ ...base, libre: load({ ...libreFile(), enabled: false }) }, true)).toEqual(forecast(base, true));
    expect(forecast({ ...layered(), stack: null }, true)).toEqual(forecast({ ...base, stack: null }, true));
  });

  test("the correction uses the layer's own past errors, per horizon as switched", () => {
    const before = forecast(base, true); // fills the cache of the stack first
    const got = forecast(layered({ personal_calibration: { "15": false, "30": true, "60": true } }), true);
    expect(got.horizons[0]!.point).toBe(105);
    // Every past error of the layer is -5, so the offset is -5 n / (n + 48).
    const offset = got.horizons[1]!.point - 105;
    const n = (-48 * offset) / (5 + offset);
    expect(n).toBeGreaterThan(1);
    expect(Math.abs(n - Math.round(n))).toBeLessThan(1e-6);
    expect(forecast(base, true)).toEqual(before);
  });

  test("the post-meal model still takes over", () => {
    const mealModel = {
      features: 20,
      gain: 1,
      horizons: [15, 30, 60, 120].map((minutes) => ({ minutes, base: minutes, low: -10, high: 10, trees: [] })),
    };
    const options = { at: end, typed: { ts: end, carbs: 60 } };
    const after = personalForecast(store, { ...layered(), mealModel }, options);
    expect(after.forecast!.kind).toBe("meal");
    // A review made only of post-meal points carries no flag.
    const eaten = new Store(openDb(":memory:"));
    flat(eaten, end);
    eaten.addMeal({ ts: end - 60 * MIN, carbs: 60, title: "飯", kind: "", note: "", photo: null });
    const review = reviewForecast(eaten, { ...layered(), mealModel }, end - 45 * MIN, end);
    expect(review.points.length).toBeGreaterThan(0);
    expect(review).not.toHaveProperty("estimate");
    expect(after.forecast).toEqual(personalForecast(store, { ...base, mealModel }, options).forecast);
  });
});

describe("server with libre.json", () => {
  const dirs: string[] = [];
  const servers: Awaited<ReturnType<typeof start>>[] = [];
  const now = toMinute(Date.now()) - 2 * MIN;
  async function serve(libre?: object, env?: Record<string, string>) {
    const dir = mkdtempSync(join(tmpdir(), "eatwat-libre-"));
    dirs.push(dir);
    for (const name of ["model.json", "replay.json"]) copyFileSync(join(FIXTURES, name), join(dir, name));
    writeFileSync(join(dir, "stack.json"), JSON.stringify(stackFile));
    if (libre) writeFileSync(join(dir, "libre.json"), JSON.stringify(libre));
    const server = await start(dir, {
      env,
      seed: (dataDir) => {
        const db = openDb(join(dataDir, "eat_wat.sqlite"));
        flat(new Store(db), now);
        db.close(true); // close() alone would release the file only at garbage collection
      },
    });
    servers.push(server);
    return server;
  }
  let none: Awaited<ReturnType<typeof start>>;
  let used: typeof none;
  let dexcom: typeof none;
  let other: typeof none;
  beforeAll(async () => {
    none = await serve(undefined, { FORECAST_SENSOR: "" });
    used = await serve(libreFile(), { FORECAST_SENSOR: "" });
    dexcom = await serve(libreFile(), { FORECAST_SENSOR: "dexcom" });
    other = await serve({ ...libreFile(), stack: { sha256: "0".repeat(64) } }, { FORECAST_SENSOR: "libre" });
  });
  afterAll(async () => {
    for (const s of servers) await s.stop();
    for (const d of dirs) rmSync(d, { recursive: true, force: true });
  });
  const get = async (server: typeof none, path = "/api/forecast") => (await server.get(path)).json();

  test("used by default; not for dexcom or a file that does not match", async () => {
    const [a, b, c, d] = [await get(none), await get(used), await get(dexcom), await get(other)];
    expect(b.forecast.estimate).toBe(true);
    expect(b.forecast).not.toEqual(a.forecast);
    expect(c.forecast).toEqual(a.forecast);
    expect(d.forecast).toEqual(a.forecast);
  });

  test("the demo does not change", async () => {
    const t = read(FIXTURES, "replay.json").readings[400][0];
    const path = `/api/demo/state?t=${t}&eat=${t}&carbs=50`;
    expect(await get(used, path)).toEqual(await get(none, path));
  });

  test("an unknown sensor stops the server", async () => {
    const dataDir = mkdtempSync(join(tmpdir(), "eatwat-libre-"));
    dirs.push(dataDir);
    const proc = Bun.spawn([process.execPath, "run", "src/server.ts"], {
      cwd: join(import.meta.dir, ".."),
      env: { ...process.env, DATA_DIR: dataDir, HOST: "127.0.0.1", PORT: "0", FORECAST_SENSOR: "medtronic" },
      stdout: "ignore",
      stderr: "pipe",
    });
    expect(await new Response(proc.stderr).text()).toContain("FORECAST_SENSOR=medtronic");
    expect(await proc.exited).toBe(1);
  });
});
