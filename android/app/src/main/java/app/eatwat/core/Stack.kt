package app.eatwat.core

import org.json.JSONArray
import org.json.JSONObject

// The 30-minute stack exported by GlucoGuard (scripts/export_q3_app_stack.py):
// the App network, boosted trees and ridge regression on the same inputs, joined
// by a linear model. 15 and 60 minutes stay with the network alone.
// Port of the web version (src/stack.ts).

const val STACK_HORIZON = 30 // minutes
private const val STACK_FEATURES = 154 // 48 steps x [relative glucose, mask, carbs], then the 10 side inputs
private const val CLIP = 8.0
private val META_INPUTS = listOf(
    "network_point", "network_rise", "network_fall",
    "boosting_point", "boosting_rise", "boosting_fall",
    "ridge_point", "ridge_rise", "ridge_fall",
    "now_mgdl",
)

/** Point is a change in mg/dL; rise and fall are log-odds. */
data class StackOutputs(val point: Double, val rise: Double, val fall: Double)

/** Arrays indexed by node; [feature] is -1 for a leaf. */
class StackTree(val feature: IntArray, val threshold: DoubleArray, val left: IntArray, val right: IntArray, val value: DoubleArray)

class Forest(val baseline: Double, val trees: List<StackTree>)

class RegressionHead(val intercept: Double, val coef: DoubleArray)

class Regression(val mean: DoubleArray, val scale: DoubleArray, val point: RegressionHead, val rise: RegressionHead, val fall: RegressionHead)

class Stack(
    val boostPoint: Forest,
    val boostRise: Forest,
    val boostFall: Forest,
    val ridge: Regression,
    val meta: Regression,
    val k: Double, // interval half width = k * max(q90 - q10, minWidth)
    val minWidth: Double,
    val riseThreshold: Double,
    val fallThreshold: Double,
)

private fun need(ok: Boolean, name: String) {
    if (!ok) throw ModelFormatException("stack.json: bad $name")
}

/** The model.json sha256 a stack file was exported for, or null. */
fun stackNetworkSha(file: JSONObject): String? = file.optJSONObject("network")?.opt("sha256") as? String

/**
 * [modelSha256] is the hex digest of the model.json in use: the stack was fitted on that network.
 * Pass null to check only the file's own shape (on import, before the model may be there).
 */
fun loadStack(file: JSONObject, modelSha256: String?): Stack {
    need((file.opt("version") as? Number)?.toDouble() == 1.0, "version")
    need(file.opt("kind") == "stack15", "kind")
    need((file.opt("horizon") as? Number)?.toDouble() == STACK_HORIZON.toDouble(), "horizon")
    val features = file.optJSONObject("features")
    need((features?.opt("count") as? Number)?.toDouble() == STACK_FEATURES.toDouble() && features.opt("rounding") == "fround", "features")
    val inputs = file.optJSONObject("meta")?.optJSONArray("inputs")
    need(inputs != null && (0 until inputs.length()).map { inputs.opt(it) } == META_INPUTS, "meta.inputs")
    if (modelSha256 != null && stackNetworkSha(file) != modelSha256) {
        throw ModelFormatException("stack.json: exported for another model.json (sha256 differs)")
    }

    fun finite(value: Any?, name: String): Double {
        val v = (value as? Number)?.toDouble()
        need(v != null && v.isFinite(), name)
        return v!!
    }
    fun numbers(value: Any?, length: Int, name: String): DoubleArray {
        need(value is JSONArray && value.length() == length, name)
        val a = value as JSONArray
        return DoubleArray(length) { finite(a.opt(it), name) }
    }
    fun tree(raw: Any?): StackTree {
        val o = raw as? JSONObject
        val size = o?.optJSONArray("feature")?.length() ?: 0
        need(size > 0, "tree")
        val (feature, threshold, left, right, value) = listOf("feature", "threshold", "left", "right", "value").map { numbers(o!!.opt(it), size, "tree $it") }
        feature.forEachIndexed { node, f ->
            need(f == Math.rint(f) && f >= -1 && f < STACK_FEATURES, "tree feature")
            if (f == -1.0) return@forEachIndexed
            // Children come after their parent, so a walk always ends.
            for (child in listOf(left[node], right[node])) {
                need(child == Math.rint(child) && child > node && child < size, "tree child")
            }
        }
        fun ints(a: DoubleArray) = IntArray(a.size) { a[it].toInt() }
        return StackTree(ints(feature), threshold, ints(left), ints(right), value)
    }
    fun forest(raw: JSONObject?): Forest {
        val trees = raw?.optJSONArray("trees")
        need(trees != null && trees.length() > 0, "boosting")
        return Forest(finite(raw!!.opt("baseline"), "baseline"), (0 until trees!!.length()).map { tree(trees.opt(it)) })
    }
    fun regression(raw: JSONObject?, width: Int, name: String): Regression {
        val scale = numbers(raw?.opt("scale"), width, "$name.scale")
        need(scale.all { it > 0 }, "$name.scale")
        fun head(output: String): RegressionHead {
            val h = raw!!.optJSONObject(output)
            return RegressionHead(finite(h?.opt("intercept"), "$name.$output"), numbers(h?.opt("coef"), width, "$name.$output"))
        }
        return Regression(numbers(raw!!.opt("mean"), width, "$name.mean"), scale, head("point"), head("rise"), head("fall"))
    }

    val boosting = file.optJSONObject("boosting")
    val interval = file.optJSONObject("interval")
    val thresholds = file.optJSONObject("thresholds")
    return Stack(
        boostPoint = forest(boosting?.optJSONObject("point")),
        boostRise = forest(boosting?.optJSONObject("rise")),
        boostFall = forest(boosting?.optJSONObject("fall")),
        ridge = regression(file.optJSONObject("ridge"), STACK_FEATURES, "ridge"),
        meta = regression(file.optJSONObject("meta"), META_INPUTS.size, "meta"),
        k = finite(interval?.opt("k"), "interval.k"),
        minWidth = finite(interval?.opt("min_width"), "interval.min_width"),
        riseThreshold = finite(thresholds?.opt("rise"), "thresholds.rise"),
        fallThreshold = finite(thresholds?.opt("fall"), "thresholds.fall"),
    )
}

private fun walk(forest: Forest, x: DoubleArray): Double {
    var total = forest.baseline
    for (t in forest.trees) {
        var node = 0
        while (t.feature[node] >= 0) node = if (x[t.feature[node]] <= t.threshold[node]) t.left[node] else t.right[node]
        total += t.value[node]
    }
    return total
}

private fun regress(r: Regression, x: DoubleArray): StackOutputs {
    val z = DoubleArray(x.size) { i -> ((x[i] - r.mean[i]) / r.scale[i]).coerceIn(-CLIP, CLIP) }
    fun out(h: RegressionHead): Double {
        var sum = h.intercept
        for (i in z.indices) sum += h.coef[i] * z[i]
        return sum
    }
    return StackOutputs(out(r.point), out(r.rise), out(r.fall))
}

/** The 154 inputs of the trees and the ridge regression. */
fun stackInputs(features: Features): DoubleArray {
    // Float32, as in training: a split threshold is often exactly a training value.
    val all = features.sequence.flatMap { it.asList() } + features.side.asList()
    return DoubleArray(all.size) { all[it].toFloat().toDouble() }
}

/** [change], [low] and [high] are relative to the current reading, mg/dL. */
class Combined(
    val boosting: StackOutputs,
    val ridge: StackOutputs,
    val change: Double,
    val low: Double,
    val high: Double,
    val rise: Double,
    val fall: Double,
    val trend: Trend,
)

/** The stack's 30-minute forecast from the network's raw outputs and its inputs. */
fun combine(stack: Stack, network: NetworkOutput, features: Features): Combined {
    val x = stackInputs(features)
    val boosting = StackOutputs(walk(stack.boostPoint, x), walk(stack.boostRise, x), walk(stack.boostFall, x))
    val ridge = regress(stack.ridge, x)
    val meta = regress(
        stack.meta,
        doubleArrayOf(
            network.point, network.rise, network.fall,
            boosting.point, boosting.rise, boosting.fall,
            ridge.point, ridge.rise, ridge.fall,
            features.now,
        ),
    )
    val half = stack.k * maxOf(network.q90 - network.q10, stack.minWidth)
    val up = meta.rise - stack.riseThreshold
    val down = meta.fall - stack.fallThreshold
    val trend = when {
        up > 0 && up >= down -> Trend.RISING
        down > 0 -> Trend.FALLING
        else -> Trend.FLAT
    }
    return Combined(boosting, ridge, meta.point, meta.point - half, meta.point + half, meta.rise, meta.fall, trend)
}
