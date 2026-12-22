// The Libre correction layer exported by GlucoGuard (scripts/export_q3_app_libre.py):
// boosted trees on the App's inputs and base outputs, fitted on FreeStyle Libre data.
// Each forest answers with a change from the current reading, mg/dL.

import type { Features, Trend } from "./forecast.ts";
import { reader, stackInputs, walk, type Forest, type Need } from "./stack.ts";

const HORIZONS = [15, 30, 60] as const;
export type LibreHorizon = (typeof HORIZONS)[number];
const EXTRA = ["stack30_change", "stack30_rise", "stack30_fall", "network15_change", "network60_change"];
const FEATURES = 154 + EXTRA.length;
const FORESTS = [
  "point15", "point30", "point60", "rise", "fall",
  "lo15", "hi15", "lo30", "hi30", "lo60", "hi60",
] as const;

type ByHorizon<T> = Record<LibreHorizon, T>;

export interface Libre {
  forests: Record<(typeof FORESTS)[number], Forest>;
  adj: ByHorizon<number>; // widens the interval, mg/dL
  use: ByHorizon<boolean>; // false: this horizon stays with the base forecast
  personalCalibration: ByHorizon<boolean>;
  thresholds: { rise: number; fall: number };
}

/**
 * The hex digests are those of the model.json and stack.json in use: the layer was
 * fitted on their outputs. Null when the file is switched off.
 */
export function loadLibre(json: unknown, modelSha256: string, stackSha256: string): Libre | null {
  const check = reader("libre.json");
  const need: Need = check.need;
  const { finite, forest } = check;
  const file = json as any;
  need(file?.version === 1, "version");
  need(file.kind === "libre15", "kind");
  need(file.horizons?.join() === HORIZONS.join(), "horizons");
  need(file.features?.count === FEATURES && file.features.rounding === "fround", "features");
  need(file.features.extra?.join() === EXTRA.join(), "features.extra");
  for (const [name, sha256] of [["model", modelSha256], ["stack", stackSha256]] as const) {
    if (file[name]?.sha256 !== sha256) {
      throw new Error(`libre.json: exported for another ${name}.json (sha256 differs)`);
    }
  }
  need(typeof file.enabled === "boolean", "enabled");

  const perHorizon = <T>(name: string, value: (raw: unknown, field: string) => T): ByHorizon<T> =>
    Object.fromEntries(HORIZONS.map((h) => [h, value(file[name]?.[h], `${name}.${h}`)])) as ByHorizon<T>;
  const flag = (raw: unknown, field: string): boolean => {
    need(typeof raw === "boolean", field);
    return raw;
  };
  const libre: Libre = {
    forests: Object.fromEntries(
      FORESTS.map((name) => [name, forest(file.forests?.[name], FEATURES, `forests.${name}`)]),
    ) as Libre["forests"],
    adj: perHorizon("adj", finite),
    use: perHorizon("use", flag),
    personalCalibration: perHorizon("personal_calibration", flag),
    thresholds: {
      rise: finite(file.thresholds?.rise, "thresholds.rise"),
      fall: finite(file.thresholds?.fall, "thresholds.fall"),
    },
  };
  return file.enabled ? libre : null;
}

/**
 * `stacked` is the stack's 30-minute output and `changes` the network's point
 * changes, ordered as forecast.ts HORIZONS (30, 15, 60).
 * `point`, `low` and `high` are relative to the current reading, mg/dL.
 */
export function libreForecast(
  libre: Libre,
  features: Features,
  stacked: { change: number; rise: number; fall: number },
  changes: readonly number[],
) {
  const base = [stacked.change, stacked.rise, stacked.fall, changes[1]!, changes[2]!];
  const x = [...stackInputs(features), ...base.map(Math.fround)];
  const raw = Object.fromEntries(FORESTS.map((name) => [name, walk(libre.forests[name], x)])) as Record<
    (typeof FORESTS)[number],
    number
  >;
  const horizons = Object.fromEntries(
    HORIZONS.map((h) => {
      const point = raw[`point${h}`];
      const low = Math.min(raw[`lo${h}`] - libre.adj[h], point);
      const high = Math.max(raw[`hi${h}`] + libre.adj[h], point);
      return [h, { point, low, high }];
    }),
  ) as ByHorizon<{ point: number; low: number; high: number }>;
  const up = raw.rise - libre.thresholds.rise;
  const down = raw.fall - libre.thresholds.fall;
  const trend: Trend = up > 0 && up >= down ? "rising" : down > 0 ? "falling" : "flat";
  return { x, base, raw, horizons, trend };
}
