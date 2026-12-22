import { afterAll, beforeAll, describe, expect, test } from "bun:test";
import { createHash } from "node:crypto";
import { copyFileSync, existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { openDb, Store } from "../src/db.ts";
import { evaluate, loadModel, type Features, type NetworkOutput } from "../src/forecast.ts";
import { personalForecast, reviewForecast, type Models } from "../src/personal.ts";
import { combine, loadStack, stackInputs } from "../src/stack.ts";
import { toMinute } from "../src/time.ts";
import { start } from "./serve.ts";

const MIN = 60_000;
const FIXTURES = join(import.meta.dir, "fixtures");
const REAL = join(import.meta.dir, "..", "model-demo");
const sha = (file: string) => createHash("sha256").update(readFileSync(file)).digest("hex");
const read = (dir: string, name: string) => JSON.parse(readFileSync(join(dir, name), "utf8"));
const SHA = sha(join(FIXTURES, "model.json"));
const model = loadModel(read(FIXTURES, "model.json"));

const zeros = (n: number) => Array.from({ length: n }, () => 0);
const leaf = { feature: [-1], threshold: [0], left: [-1], right: [-1], value: [0] };

/** A small stack: by default the meta-learner answers with constants. */
function stackFile(meta: { point?: number; rise?: number; fall?: number; k?: number } = {}) {
  const constant = (width: number, intercept: number) => ({ intercept, coef: zeros(width) });
  const forest = () => ({ baseline: 0, trees: [leaf] });
  return {
    version: 1,
    kind: "stack15",
    horizon: 30,
    network: { file: "model.json", sha256: SHA },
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
      point: constant(10, meta.point ?? 0),
      rise: constant(10, meta.rise ?? -5),
      fall: constant(10, meta.fall ?? -5),
    },
    interval: { kind: "width_g1.0", k: meta.k ?? 0.5, min_width: 1 },
    thresholds: { rise: -1, fall: -0.5 },
  };
}

const hasReal = ["model.json", "replay.json", "stack.json", "stack_golden.json"].every((f) => existsSync(join(REAL, f)));

test.skipIf(!hasReal)(
  "model-demo stack golden",
  () => {
    const real = loadModel(read(REAL, "model.json"));
    const stack = loadStack(read(REAL, "stack.json"), sha(join(REAL, "model.json")));
    const replay = read(REAL, "replay.json");
    const readings = (replay.readings as [number, number][]).map(([ts, mgdl]) => ({ ts, mgdl }));
    const meals = (replay.meals as [number, number][]).map(([ts, carbs]) => ({ ts, carbs }));
    const golden = read(REAL, "stack_golden.json");
    expect(golden.cases.length).toBe(50);
    expect(stackInputs(evaluate(real, readings, meals, golden.cases[0].t)!.features)).toEqual(golden.x_of_first_case);

    let worst = 0;
    const close = (actual: number[], expected: number[]) => {
      expect(actual.length).toBe(expected.length);
      actual.forEach((v, i) => (worst = Math.max(worst, Math.abs(v - expected[i]!))));
    };
    for (const expected of golden.cases) {
      const { features, network } = evaluate(real, readings, meals, expected.t)!;
      const got = combine(stack, network, features);
      const { now } = features;
      close([now], [expected.now]);
      close([network.point, network.rise, network.fall, network.q10, network.q90], expected.network);
      close([got.boosting.point, got.boosting.rise, got.boosting.fall], expected.boosting);
      close([got.ridge.point, got.ridge.rise, got.ridge.fall], expected.ridge);
      close([got.rise, got.fall], [expected.rise, expected.fall]);
      close([now + got.change, now + got.low, now + got.high], [expected.point, expected.low, expected.high]);
      expect(got.trend).toBe(expected.trend);
    }
    console.log(`stack golden: largest difference ${worst.toExponential(2)}`);
    expect(worst).toBeLessThan(0.01);
  },
  60_000,
);

describe("combine", () => {
  const network: NetworkOutput = { point: 3, q10: -10, q90: 20, rise: 0, fall: 0 };
  // (159 - 130) / 50 = 0.58 lies above its Float32 value, which is where the split is.
  const features: Features = {
    now: 159,
    sequence: Array.from({ length: 48 }, () => [0, 1, 0]),
    side: [0.58, ...zeros(9)],
  };

  test("trees read Float32 inputs; the interval surrounds the stack point", () => {
    const file = stackFile({ k: 0.5 });
    file.boosting.point = {
      baseline: 1,
      trees: [{ feature: [144, -1, -1], threshold: [Math.fround(0.58), 0, 0], left: [1, -1, -1], right: [2, -1, -1], value: [0, 2, 4] }],
    };
    file.meta.point.coef[3] = 1; // boosting_point
    const got = combine(loadStack(file, SHA), network, features);
    expect(got.boosting.point).toBe(3); // left branch
    expect([got.change, got.low, got.high, got.trend]).toEqual([3, -12, 18, "flat"]);
  });

  test("the interval has a minimum width; trend from the thresholds", () => {
    const narrow = { ...network, q10: 5, q90: 5 };
    const trend = (rise: number, fall: number) => combine(loadStack(stackFile({ rise, fall }), SHA), narrow, features);
    expect(trend(-5, -5).high - trend(-5, -5).low).toBe(1);
    expect(trend(0, -5).trend).toBe("rising");
    expect(trend(-5, 0).trend).toBe("falling");
    expect(trend(0, 0).trend).toBe("rising"); // 1 over the rise threshold, 0.5 over the fall one
    expect(trend(-0.9, 0.5).trend).toBe("falling");
  });

  test("loadStack rejects another network and damaged files", () => {
    expect(() => loadStack(stackFile(), "0".repeat(64))).toThrow("sha256");
    const reordered = stackFile();
    reordered.meta.inputs.reverse();
    expect(() => loadStack(reordered, SHA)).toThrow("meta.inputs");
    const looping = stackFile();
    looping.boosting.rise.trees = [{ feature: [0], threshold: [0], left: [0], right: [0], value: [0] }];
    expect(() => loadStack(looping, SHA)).toThrow("child");
    const short = stackFile();
    short.ridge.point.coef.pop();
    expect(() => loadStack(short, SHA)).toThrow("ridge.point");
  });
});

/** Flat 100 mg/dL every 15 minutes for four days, ending at `end` (UTC ms). */
function flat(store: Store, end: number) {
  store.upsertReadings(
    Array.from({ length: 4 * 96 }, (_, k) => ({ ts: end - k * 15 * MIN, mgdl: 100, source: "graph", trend: null })),
  );
}

describe("the stack in the user's forecasts", () => {
  const store = new Store(openDb(":memory:"));
  const end = Date.UTC(2026, 0, 10, 8, 0);
  flat(store, end);
  const plain: Models = { model, mealModel: null };
  const stacked: Models = { ...plain, stack: loadStack(stackFile({ point: 20, rise: 9 }), SHA) };
  const horizons = (models: Models, calibrate: boolean) =>
    personalForecast(store, models, { at: end, calibrate }).forecast!;

  test("30 minutes and the trend come from the stack, 15 and 60 from the network", () => {
    const a = horizons(plain, false);
    const b = horizons(stacked, false);
    expect([b.horizons[0], b.horizons[2]]).toEqual([a.horizons[0]!, a.horizons[2]!]);
    expect(b.horizons[1]!.minutes).toBe(30);
    expect(b.horizons[1]!.point).toBe(120);
    expect(b.trend).toBe("rising");
  });

  test("the correction uses the errors of the predictor in use", () => {
    const before = horizons(plain, true); // fills the cache for the network first
    const after = horizons(stacked, true);
    expect([after.horizons[0], after.horizons[2]]).toEqual([before.horizons[0]!, before.horizons[2]!]);
    // Every past stack error is -20, so the offset is -20 n / (n + 48).
    const offset = after.horizons[1]!.point - 120;
    const n = (-48 * offset) / (20 + offset);
    expect(n).toBeGreaterThan(1);
    expect(Math.abs(n - Math.round(n))).toBeLessThan(1e-6);
  });

  test("review and a meal tried out", () => {
    const review = reviewForecast(store, stacked, end - 120 * MIN, end, { calibrate: false });
    expect(review.points.every((p) => p.point === 120)).toBe(true);
    expect(review.mae).toBe(20);
    const tried = personalForecast(store, stacked, { at: end, typed: { ts: end, carbs: 60 }, calibrate: false });
    expect(tried.forecast!.horizons[1]!.point).toBe(120);
    expect(tried.without!.horizons[1]!.point).toBe(120);
  });

  test("the post-meal model still takes over", () => {
    const mealModel = {
      features: 20,
      gain: 1,
      horizons: [15, 30, 60, 120].map((minutes) => ({ minutes, base: minutes, low: -10, high: 10, trees: [] })),
    };
    const eaten = { ts: end, carbs: 60 };
    const after = personalForecast(store, { ...stacked, mealModel }, { at: end, typed: eaten });
    expect(after.forecast).toEqual(personalForecast(store, { ...plain, mealModel }, { at: end, typed: eaten }).forecast);
    expect(after.forecast!.kind).toBe("meal");
  });
});

describe("server with stack.json", () => {
  const dirs: string[] = [];
  const servers: Awaited<ReturnType<typeof start>>[] = [];
  const now = toMinute(Date.now()) - 2 * MIN;
  async function serve(stack?: object) {
    const dir = mkdtempSync(join(tmpdir(), "eatwat-stack-"));
    dirs.push(dir);
    for (const name of ["model.json", "replay.json"]) copyFileSync(join(FIXTURES, name), join(dir, name));
    if (stack) writeFileSync(join(dir, "stack.json"), JSON.stringify(stack));
    const server = await start(dir, {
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
  let other: typeof none;
  beforeAll(async () => {
    none = await serve();
    used = await serve(stackFile({ rise: 9, k: 100 }));
    other = await serve({ ...stackFile({ rise: 9, k: 100 }), network: { sha256: "0".repeat(64) } });
  });
  afterAll(async () => {
    for (const s of servers) await s.stop();
    for (const d of dirs) rmSync(d, { recursive: true, force: true });
  });
  const get = async (server: typeof none, path: string) => (await server.get(path)).json();
  const width = (s: any) => s.forecast.horizons[1].high - s.forecast.horizons[1].low;

  test("used for the user's data when it matches model.json, else ignored", async () => {
    const [a, b, c] = [await get(none, "/api/forecast"), await get(used, "/api/forecast"), await get(other, "/api/forecast")];
    expect(width(b)).toBeGreaterThanOrEqual(200);
    expect(b.forecast.trend).toBe("rising");
    expect(c.forecast).toEqual(a.forecast);
  });

  test("the demo does not change", async () => {
    const t = read(FIXTURES, "replay.json").readings[400][0];
    const path = `/api/demo/state?t=${t}&eat=${t}&carbs=50`;
    expect(await get(used, path)).toEqual(await get(none, path));
  });
});
