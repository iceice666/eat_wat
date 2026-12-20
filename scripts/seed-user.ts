// Fill an empty data directory with a test user's record, moved by whole days so that it ends "now".
//
//   bun scripts/seed-user.ts --data-dir <dir> [--now <ISO>] [--source <file>]
//
// The source file (default model-demo/user014.json) holds local wall-clock times encoded as UTC ms;
// the database gets real epoch ms, so the time of day stays the same in this computer's time zone.

import { mkdirSync } from "node:fs";
import { join, resolve } from "node:path";
import { parseArgs } from "node:util";
import { openDb, Store } from "../src/db.ts";
import { toMinute } from "../src/time.ts";

const MIN = 60_000;
const DAY = 1440 * MIN;
const HISTORY = 3 * DAY;
const FRESH = 15 * MIN;

interface Source {
  readings: [number, number][];
  meals: [number, number, string][];
}

function fail(message: string): never {
  console.error(message);
  process.exit(1);
}

const asLocalUtc = (ms: number) => ms - new Date(ms).getTimezoneOffset() * MIN;

function fromLocalUtc(ms: number): number {
  const d = new Date(ms);
  return new Date(
    d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate(),
    d.getUTCHours(), d.getUTCMinutes(), d.getUTCSeconds(),
  ).getTime();
}

const mealKind = (hour: number) =>
  hour >= 5 && hour < 10 ? "早餐" : hour < 14 && hour >= 10 ? "午餐" : hour >= 14 && hour < 17 ? "點心"
    : hour >= 17 && hour < 21 ? "晚餐" : "宵夜";

/** The smallest whole-day shift (the most history) that leaves a fresh reading with 3 days before it. */
function dayShift(times: number[], localNow: number): number | null {
  const first = times[0]!;
  const last = times[times.length - 1]!;
  for (let k = Math.floor((localNow - last) / DAY); localNow - k * DAY - first >= HISTORY; k++) {
    const cut = localNow - k * DAY;
    const latest = times.findLast((t) => t <= cut);
    if (latest !== undefined && cut - latest <= FRESH && latest - first >= HISTORY) return k * DAY;
  }
  return null;
}

const { values } = parseArgs({
  options: { "data-dir": { type: "string" }, now: { type: "string" }, source: { type: "string" } },
});
if (!values["data-dir"]) fail("用法：bun scripts/seed-user.ts --data-dir <目錄> [--now <ISO>]");
const now = values.now === undefined ? Date.now() : Date.parse(values.now);
if (!Number.isFinite(now)) fail(`--now 不是可解析的時間：${values.now}`);

const sourcePath = resolve(values.source ?? join(import.meta.dir, "../model-demo/user014.json"));
if (!(await Bun.file(sourcePath).exists())) fail(`找不到來源檔：${sourcePath}`);
const source = (await Bun.file(sourcePath).json()) as Source;
const readings = [...source.readings].sort((a, b) => a[0] - b[0]);
if (!readings.length) fail("來源檔沒有讀值");

const shift = dayShift(readings.map((r) => r[0]), asLocalUtc(now));
if (shift === null) fail("紀錄中找不到符合條件的日期（最新讀值距現在 15 分鐘內，且之前至少 3 天）");

const move = (ts: number) => toMinute(fromLocalUtc(ts + shift));
const rows = readings
  .map(([ts, mgdl]) => ({ ts: move(ts), mgdl, source: "graph", trend: null }))
  .filter((r) => r.ts <= now);
const meals = source.meals
  .map(([ts, carbs, text]) => ({
    ts: move(ts),
    title: text.slice(0, 200) || "餐點",
    kind: mealKind(new Date(ts).getUTCHours()),
    carbs,
    note: text.length > 200 ? text.slice(0, 2000) : "",
    photo: null,
  }))
  .filter((m) => m.ts <= now && m.ts >= rows[0]!.ts - DAY);

const dataDir = resolve(values["data-dir"]);
mkdirSync(dataDir, { recursive: true });
const db = openDb(join(dataDir, "eat_wat.sqlite"));
const store = new Store(db);
const used = db.query("SELECT (SELECT COUNT(*) FROM readings) + (SELECT COUNT(*) FROM meals) AS n").get() as { n: number };
if (used.n) fail(`資料庫已有資料，拒絕寫入：${dataDir}`);

db.transaction(() => {
  store.upsertReadings(rows);
  for (const m of meals) store.addMeal(m);
})();
const stats = store.readingStats();
db.close();
console.log(`讀值 ${stats.count} 筆、餐 ${meals.length} 筆、最新讀值 ${new Date(stats.last!).toLocaleString("sv-SE")}（${new Date(stats.last!).toISOString()}）`);
