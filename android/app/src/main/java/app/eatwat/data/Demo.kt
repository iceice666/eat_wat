package app.eatwat.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.eatwat.core.ForecastModel
import app.eatwat.core.MealModel
import app.eatwat.core.Recording
import app.eatwat.core.Stack
import app.eatwat.core.isRecording
import app.eatwat.core.isZip
import app.eatwat.core.loadMealModel
import app.eatwat.core.loadModel
import app.eatwat.core.loadRecording
import app.eatwat.core.loadStack
import app.eatwat.core.readLimited
import app.eatwat.core.unzipNamed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Forecast files imported in Settings, kept in the app's private folder:
 * model.json (LSTM weights), replay.json (a fixed recording for the demo tab),
 * the optional meal.json (post-meal model) and the optional stack.json (30-minute
 * stack, used for the user's own data only). The same files as the web
 * version's DEMO_DIR. They are never part of the APK or the user's database.
 */
class Demo(
    val kind: String, // model.json kind; "linear" cannot be evaluated here, as on the web
    val model: ForecastModel?,
    val mealModel: MealModel?,
    val recording: Recording?,
    val stack: Stack?, // only when stack.json was exported for this model.json
    val stackProblem: String?, // why a stack.json that is there is not used
)

/** What Settings shows about the imported files. */
data class DemoInfo(
    val kind: String?,
    val canForecast: Boolean,
    val hasMealModel: Boolean,
    val source: String?,
    val replayReadings: Int,
    val hasStack: Boolean = false,
    val stackProblem: String? = null,
) {
    val hasReplay get() = source != null
    /** The demo tab needs both model.json and replay.json, as on the web. */
    val showTab get() = kind != null && hasReplay
}

object DemoStore {
    private const val DIR = "model-demo"
    private const val MAX_BYTES = 64L * 1024 * 1024
    private val NAMES = listOf("model.json", "replay.json", "meal.json", "stack.json")

    private val _version = MutableStateFlow(0)
    /** Goes up after every import or removal. */
    val version: StateFlow<Int> = _version

    private var cacheKey: List<Long>? = null
    private var cache: Demo? = null

    private fun dir(ctx: Context) = File(ctx.filesDir, DIR)

    private fun read(file: File) = JSONObject(file.readText())

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Parsed files, or null without model.json. Cached until a file changes. Call off the main thread. */
    @Synchronized
    fun load(ctx: Context): Demo? {
        val files = NAMES.map { File(dir(ctx), it) }
        val key = files.flatMap { listOf(it.lastModified(), it.length()) }
        if (key == cacheKey) return cache
        val (modelFile, replayFile, mealFile) = files
        val stackFile = files[3]
        cache = runCatching {
            if (!modelFile.exists()) return@runCatching null
            val bytes = modelFile.readBytes()
            val raw = JSONObject(String(bytes, Charsets.UTF_8))
            val kind = raw.optString("kind")
            val model = if (kind == "lstm") loadModel(raw) else null
            // The stack was fitted on one network: checked against the model.json in use now.
            val stack = if (model != null && stackFile.exists()) runCatching { loadStack(read(stackFile), sha256(bytes)) } else null
            Demo(
                kind = kind,
                model = model,
                mealModel = if (model != null && mealFile.exists()) loadMealModel(read(mealFile)) else null,
                recording = if (replayFile.exists()) loadRecording(read(replayFile)) else null,
                stack = stack?.getOrNull(),
                stackProblem = stack?.exceptionOrNull()?.let {
                    if (it.message.orEmpty().contains("sha256")) "不是為目前的 model.json 匯出的，不使用" else "格式不符，不使用"
                },
            )
        }.getOrNull() // files are checked on import; a broken one just hides the feature
        cacheKey = key
        return cache
    }

    fun info(ctx: Context): DemoInfo? = load(ctx)?.let {
        DemoInfo(
            it.kind, it.model != null, it.mealModel != null, it.recording?.source, it.recording?.readings?.size ?: 0,
            hasStack = it.stack != null,
            stackProblem = it.stackProblem ?: if (it.stack == null && File(dir(ctx), "stack.json").exists()) "需要可用的 LSTM model.json" else null,
        )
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

    /** Checks one file by its content and writes it to [folder]. Returns its label for the user. */
    private fun save(folder: File, bytes: ByteArray): String {
        val json = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrElse { error("不是 JSON 檔") }
        val (target, label) = when {
            isRecording(json) -> loadRecording(json).let { "replay.json" to "重播紀錄（${it.readings.size} 筆）" }
            json.optString("kind") == "lstm" -> loadModel(json).let { "model.json" to "LSTM 模型" }
            json.optString("kind") == "linear" -> "model.json" to "線性模型（App 只顯示讀值）"
            json.optString("kind") == "trees" -> loadMealModel(json).let { "meal.json" to "餐後模型" }
            // Its model.json may come later; whether they match is checked on load.
            json.optString("kind") == "stack15" -> loadStack(json, null).let { "stack.json" to "30 分鐘組合模型" }
            else -> error("認不得的檔案，需要 model.json、replay.json、meal.json 或 stack.json")
        }
        val tmp = File(folder, "$target.tmp")
        tmp.writeBytes(bytes) // byte for byte, so model.json keeps the sha256 stack.json names
        if (!tmp.renameTo(File(folder, target))) error("寫入失敗")
        return label
    }

    /**
     * Checks each file by its content (file names from the picker are not reliable)
     * and copies the good ones in. A zip is unpacked first; in it only the names in
     * [NAMES] count. Returns a message for the user. Call off the main thread.
     */
    fun import(ctx: Context, uris: List<Uri>): String {
        val done = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val folder = dir(ctx).apply { mkdirs() }
        for (uri in uris) {
            val name = displayName(ctx, uri)
            runCatching {
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { readLimited(it, MAX_BYTES) } ?: error("讀不到檔案")
                if (isZip(bytes)) {
                    unzipNamed(bytes, NAMES, MAX_BYTES).ifEmpty { error("zip 裡沒有 model.json、replay.json、meal.json 或 stack.json") }
                } else {
                    listOf(name to bytes)
                }
            }.onSuccess { files ->
                for ((file, bytes) in files) {
                    runCatching { save(folder, bytes) }.onSuccess { done += it }.onFailure { failed += "$file：${it.message}" }
                }
            }.onFailure { failed += "$name：${it.message}" }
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
