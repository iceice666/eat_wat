// The 30-minute stack exported by GlucoGuard (scripts/export_q3_app_stack.py):
// the App network, boosted trees and ridge regression on the same inputs, joined
// by a linear model. 15 and 60 minutes stay with the network alone.

import type { Features, NetworkOutput, Trend } from "./forecast.ts";

export const STACK_HORIZON = 30; // minutes
const FEATURES = 154; // 48 steps x [relative glucose, mask, carbs], then the 10 side inputs
const CLIP = 8;
const OUTPUTS = ["point", "rise", "fall"] as const;
const META_INPUTS = [
  "network_point", "network_rise", "network_fall",
  "boosting_point", "boosting_rise", "boosting_fall",
  "ridge_point", "ridge_rise", "ridge_fall",
  "now_mgdl",
];

type Output = (typeof OUTPUTS)[number];
/** Point is a change in mg/dL; rise and fall are log-odds. */
type Outputs = Record<Output, number>;

export interface Tree {
  feature: number[]; // -1: leaf
  threshold: number[];
  left: number[];
  right: number[];
  value: number[];
}

export interface Forest {
  baseline: number;
  trees: Tree[];
}

interface Regression {
  mean: number[];
  scale: number[];
  heads: Record<Output, { intercept: number; coef: number[] }>;
}

export interface Stack {
  boosting: Record<Output, Forest>;
  ridge: Regression;
  meta: Regression;
  k: number; // interval half width = k * max(q90 - q10, minWidth)
  minWidth: number;
  thresholds: { rise: number; fall: number };
}

export type Need = (ok: unknown, name: string) => asserts ok;

/** Checks for an exported model file; an error names the file and the bad field. */
export function reader(file: string) {
  function need(ok: unknown, name: string): asserts ok {
    if (!ok) throw new Error(`${file}: bad ${name}`);
  }
  const finite = (value: unknown, name: string): number => {
    need(typeof value === "number" && Number.isFinite(value), name);
    return value;
  };
  const numbers = (value: unknown, length: number, name: string): number[] => {
    need(Array.isArray(value) && value.length === length, name);
    for (const v of value) finite(v, name);
    return value as number[];
  };
  /** Boosted trees over `features` inputs. */
  const forest = (raw: any, features: number, name: string): Forest => {
    const tree = (node: any): Tree => {
      const size: number = node?.feature?.length;
      need(size > 0, "tree");
      const [feature, threshold, left, right, value] = (["feature", "threshold", "left", "right", "value"] as const).map(
        (key) => numbers(node[key], size, `tree ${key}`),
      ) as [number[], number[], number[], number[], number[]];
      feature.forEach((f, at) => {
        need(Number.isInteger(f) && f >= -1 && f < features, "tree feature");
        if (f === -1) return;
        // Children come after their parent, so a walk always ends.
        for (const child of [left[at]!, right[at]!]) {
          need(Number.isInteger(child) && child > at && child < size, "tree child");
        }
      });
      return { feature, threshold, left, right, value };
    };
    need(Array.isArray(raw?.trees) && raw.trees.length, name);
    return { baseline: finite(raw.baseline, "baseline"), trees: raw.trees.map(tree) };
  };
  return { need, finite, numbers, forest };
}

/** `modelSha256` is the hex digest of the model.json in use: the stack was fitted on that network. */
export function loadStack(json: unknown, modelSha256: string): Stack {
  const check = reader("stack.json");
  const need: Need = check.need;
  const { finite, numbers, forest } = check;
  const file = json as any;
  need(file?.version === 1, "version");
  need(file.kind === "stack15", "kind");
  need(file.horizon === STACK_HORIZON, "horizon");
  need(file.features?.count === FEATURES && file.features.rounding === "fround", "features");
  need(file.meta?.inputs?.join() === META_INPUTS.join(), "meta.inputs");
  if (file.network?.sha256 !== modelSha256) {
    throw new Error("stack.json: exported for another model.json (sha256 differs)");
  }

  const regression = (raw: any, width: number, name: string): Regression => {
    const scale = numbers(raw?.scale, width, `${name}.scale`);
    need(scale.every((s) => s > 0), `${name}.scale`);
    const head = (output: Output) => ({
      intercept: finite(raw[output]?.intercept, `${name}.${output}`),
      coef: numbers(raw[output]?.coef, width, `${name}.${output}`),
    });
    return {
      mean: numbers(raw.mean, width, `${name}.mean`),
      scale,
      heads: { point: head("point"), rise: head("rise"), fall: head("fall") },
    };
  };

  return {
    boosting: {
      point: forest(file.boosting?.point, FEATURES, "boosting"),
      rise: forest(file.boosting?.rise, FEATURES, "boosting"),
      fall: forest(file.boosting?.fall, FEATURES, "boosting"),
    },
    ridge: regression(file.ridge, FEATURES, "ridge"),
    meta: regression(file.meta, META_INPUTS.length, "meta"),
    k: finite(file.interval?.k, "interval.k"),
    minWidth: finite(file.interval?.min_width, "interval.min_width"),
    thresholds: {
      rise: finite(file.thresholds?.rise, "thresholds.rise"),
      fall: finite(file.thresholds?.fall, "thresholds.fall"),
    },
  };
}

export function walk(forest: Forest, x: readonly number[]): number {
  let total = forest.baseline;
  for (const { feature, threshold, left, right, value } of forest.trees) {
    let node = 0;
    while (feature[node]! >= 0) node = x[feature[node]!]! <= threshold[node]! ? left[node]! : right[node]!;
    total += value[node]!;
  }
  return total;
}

function regress({ mean, scale, heads }: Regression, x: readonly number[]): Outputs {
  const z = x.map((v, i) => Math.min(CLIP, Math.max(-CLIP, (v - mean[i]!) / scale[i]!)));
  const out = ({ intercept, coef }: { intercept: number; coef: number[] }) =>
    z.reduce((sum, v, i) => sum + coef[i]! * v, intercept);
  return { point: out(heads.point), rise: out(heads.rise), fall: out(heads.fall) };
}

/** The 154 inputs of the trees and the ridge regression. */
export function stackInputs({ sequence, side }: Features): number[] {
  // Float32, as in training: a split threshold is often exactly a training value.
  return [...sequence.flat(), ...side].map(Math.fround);
}

/**
 * The stack's 30-minute forecast from the network's raw outputs and its inputs.
 * `change`, `low` and `high` are relative to the current reading, mg/dL.
 */
export function combine(stack: Stack, network: NetworkOutput, features: Features) {
  const x = stackInputs(features);
  const boosting: Outputs = {
    point: walk(stack.boosting.point, x),
    rise: walk(stack.boosting.rise, x),
    fall: walk(stack.boosting.fall, x),
  };
  const ridge = regress(stack.ridge, x);
  const { point: change, rise, fall } = regress(stack.meta, [
    network.point, network.rise, network.fall,
    boosting.point, boosting.rise, boosting.fall,
    ridge.point, ridge.rise, ridge.fall,
    features.now,
  ]);
  const half = stack.k * Math.max(network.q90 - network.q10, stack.minWidth);
  const up = rise - stack.thresholds.rise;
  const down = fall - stack.thresholds.fall;
  const trend: Trend = up > 0 && up >= down ? "rising" : down > 0 ? "falling" : "flat";
  return { boosting, ridge, change, low: change - half, high: change + half, rise, fall, trend };
}
