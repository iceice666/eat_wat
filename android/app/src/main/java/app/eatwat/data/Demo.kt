package app.eatwat.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.eatwat.core.ForecastModel
import app.eatwat.core.MealModel
import app.eatwat.core.Recording
import app.eatwat.core.isRecording
import app.eatwat.core.loadMealModel
import app.eatwat.core.loadModel
import app.eatwat.core.loadRecording
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File

/**
 * Forecast files imported in Settings, kept in the app's private folder:
 * model.json (LSTM weights), replay.json (a fixed recording for the demo tab) and
 * the optional meal.json (post-meal model). The same files as the web
 * version's DEMO_DIR. They are never part of the APK or the user's database.
 */
class Demo(
    val kind: String, // model.json kind; "linear" cannot be evaluated here, as on the web
    val model: ForecastModel?,
    val mealModel: MealModel?,
    val recording: Recording?,
)

/** What Settings shows about the imported files. */
data class DemoInfo(
    val kind: String?,
    val canForecast: Boolean,
    val hasMealModel: Boolean,
    val source: String?,
    val replayReadings: Int,
) {
    val hasReplay get() = source != null
    /** The demo tab needs both model.json and replay.json, as on the web. */
    val showTab get() = kind != null && hasReplay
}

object DemoStore {
    private const val DIR = "model-demo"
    private const val MAX_BYTES = 64L * 1024 * 1024
    private val NAMES = listOf("model.json", "replay.json", "meal.json")

    private val _version = MutableStateFlow(0)
    /** Goes up after every import or removal. */
    val version: StateFlow<Int> = _version

    private var cacheKey: List<Long>? = null
    private var cache: Demo? = null

    private fun dir(ctx: Context) = File(ctx.filesDir, DIR)

    private fun read(file: File) = JSONObject(file.readText())

    /** Parsed files, or null without model.json. Cached until a file changes. Call off the main thread. */
    @Synchronized
    fun load(ctx: Context): Demo? {
        val files = NAMES.map { File(dir(ctx), it) }
        val key = files.flatMap { listOf(it.lastModified(), it.length()) }
        if (key == cacheKey) return cache
        val (modelFile, replayFile, mealFile) = files
        cache = runCatching {
            if (!modelFile.exists()) return@runCatching null
            val raw = read(modelFile)
            val kind = raw.optString("kind")
            val model = if (kind == "lstm") loadModel(raw) else null
            Demo(
                kind = kind,
                model = model,
                mealModel = if (model != null && mealFile.exists()) loadMealModel(read(mealFile)) else null,
                recording = if (replayFile.exists()) loadRecording(read(replayFile)) else null,
            )
        }.getOrNull() // files are checked on import; a broken one just hides the feature
        cacheKey = key
        return cache
    }

    fun info(ctx: Context): DemoInfo? = load(ctx)?.let {
        DemoInfo(it.kind, it.model != null, it.mealModel != null, it.recording?.source, it.recording?.readings?.size ?: 0)
    } ?: File(dir(ctx), "replay.json").takeIf { it.exists() }?.let {
        // A recording without a model: shown so the user knows what is still missing.
        DemoInfo(null, false, false, runCatching { loadRecording(read(it)).source }.getOrNull() ?: "", 0)
    }

    private fun displayName(ctx: Context, uri: Uri): String =
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "檔案"

    /**
     * Checks each file by its content (file names from the picker are not reliable)
     * and copies the good ones in. Returns a message for the user. Call off the main thread.
     */
    fun import(ctx: Context, uris: List<Uri>): String {
        val done = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val folder = dir(ctx).apply { mkdirs() }
        for (uri in uris) {
            val name = displayName(ctx, uri)
            runCatching {
                val text = ctx.contentResolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_BYTES) error("檔案太大")
                    }
                    out.toString(Charsets.UTF_8.name())
                } ?: error("讀不到檔案")
                val json = runCatching { JSONObject(text) }.getOrElse { error("不是 JSON 檔") }
                val (target, label) = when {
                    isRecording(json) -> loadRecording(json).let { "replay.json" to "重播紀錄（${it.readings.size} 筆）" }
                    json.optString("kind") == "lstm" -> loadModel(json).let { "model.json" to "LSTM 模型" }
                    json.optString("kind") == "linear" -> "model.json" to "線性模型（App 只顯示讀值）"
                    json.optString("kind") == "trees" -> loadMealModel(json).let { "meal.json" to "餐後模型" }
                    else -> error("認不得的檔案，需要 model.json、replay.json 或 meal.json")
                }
                val tmp = File(folder, "$target.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(File(folder, target))) error("寫入失敗")
                label
            }.onSuccess { done += it }.onFailure { failed += "$name：${it.message}" }
        }
        if (done.isNotEmpty()) _version.value++
        return buildList {
            if (done.isNotEmpty()) add("已匯入：${done.joinToString("、")}")
            if (failed.isNotEmpty()) add("失敗：${failed.joinToString("；")}")
        }.joinToString("\n").ifEmpty { "沒有選擇檔案" }
    }

    fun clear(ctx: Context) {
        dir(ctx).deleteRecursively()
        synchronized(this) { cacheKey = null; cache = null }
        _version.value++
    }
}
