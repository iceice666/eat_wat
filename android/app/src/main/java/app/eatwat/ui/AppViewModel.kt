package app.eatwat.ui

import android.app.Application
import android.content.SharedPreferences
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.eatwat.core.CurvePoint
import app.eatwat.core.DAY_MS
import app.eatwat.core.ForecastMeal
import app.eatwat.core.MIN_MS
import app.eatwat.core.MealResponse
import app.eatwat.core.Models
import app.eatwat.core.PersonalForecast
import app.eatwat.core.Point
import app.eatwat.core.Reading
import app.eatwat.core.Review
import app.eatwat.core.analyzeMeal
import app.eatwat.core.parseLibreViewCsv
import app.eatwat.core.personalForecast
import app.eatwat.core.relativeCurve
import app.eatwat.core.reviewForecast
import app.eatwat.data.Db
import app.eatwat.data.DbForecastStore
import app.eatwat.data.DemoInfo
import app.eatwat.data.DemoStore
import app.eatwat.data.Meal
import app.eatwat.data.Photos
import app.eatwat.data.ReadingStats
import app.eatwat.data.SecureStore
import app.eatwat.data.SyncRunner
import app.eatwat.data.SyncState
import app.eatwat.data.mealsCsv
import app.eatwat.data.readingsCsv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

data class MealRow(val meal: Meal, val response: MealResponse, val curve: List<CurvePoint>) {
    val inProgress: Boolean get() = System.currentTimeMillis() < meal.ts + 180 * MIN_MS
}

data class SyncStatus(
    val hasCredentials: Boolean = false,
    val email: String = "",
    val mock: Boolean = false,
    val paused: Boolean = false,
    val lastAttempt: Long? = null,
    val lastSuccess: Long? = null,
    val lastError: String? = null,
    val region: String = "",
    val patientName: String? = null,
    val connections: String = "",
    val timeWarning: String? = null,
)

/** The day's look-back of past 30-minute forecasts. */
data class DayReview(val day: LocalDate, val review: Review)

enum class SortKey { TIME, TITLE, CARBS, DELTA, TO_PEAK, DELTA2H, IAUC }

data class UiState(
    val day: LocalDate = LocalDate.now(),
    val dayReadings: List<Reading> = emptyList(),
    val dayMeals: List<MealRow> = emptyList(),
    val rangeDays: Int = 14,
    val analysis: List<MealRow> = emptyList(),
    /** meal id -> color slot; the color follows the meal, not its rank. */
    val slots: Map<Long, Int> = emptyMap(),
    val filter: String = "",
    val sort: SortKey = SortKey.TIME,
    val sortDesc: Boolean = true,
    val latest: Reading? = null,
    val stats: ReadingStats = ReadingStats(0, null, null),
    val status: SyncStatus = SyncStatus(),
    val titles: List<String> = emptyList(),
    val syncing: Boolean = false,
    val message: String? = null,
    val loaded: Boolean = false,
    val demo: DemoInfo? = null,
    /** The forecast from the latest reading (core/Personal.kt); null without a usable model. */
    val own: PersonalForecast? = null,
    /** Null while it is computed or without a usable model. */
    val review: DayReview? = null,
    /** Chart range while a forecast is shown: the last hours and the forecast, or the whole day. */
    val nearRange: Boolean = true,
)

const val MAX_SLOTS = 8

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    private val db = Db.get(app)
    private val store = DbForecastStore(db)
    private val secure = SecureStore(app)
    private val syncState = SyncState(app)
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshAll() }

    init {
        syncState.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        // Also the first load: the flow starts with its current value.
        viewModelScope.launch { DemoStore.version.collect { refreshAll() } }
    }

    override fun onCleared() {
        syncState.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
    }

    private fun dayStart(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun analyze(m: Meal, now: Long): MealRow {
        val pts = db.readings(m.ts - 40 * MIN_MS, m.ts + 185 * MIN_MS).map { Point(it.ts, it.mgdl) }
        val others = db.meals(m.ts - 180 * MIN_MS, m.ts + 180 * MIN_MS).filter { it.id != m.id }.map { it.ts }
        val r = analyzeMeal(m.ts, pts, others, now)
        return MealRow(m, r, relativeCurve(m.ts, pts, r.baseline))
    }

    /** The imported models, or null when none can forecast. Call off the main thread. */
    private fun models(): Models? = DemoStore.load(ctx)?.takeIf { it.model != null }?.let { Models(it.model, it.mealModel, it.stack) }

    private fun ownForecast(): PersonalForecast? = models()?.let { personalForecast(store, it, zone) }

    // Recomputing a whole day takes a moment: the rest of the page does not wait for it,
    // and it is computed again only when the data changed.
    private var reviewJob: Job? = null
    private var reviewKey: List<Any?>? = null // of the review on screen
    private var pendingKey: List<Any?>? = null // of the one being computed

    private fun loadReview(s: UiState) {
        val day = s.day
        val meals = s.dayMeals.map { it.meal.ts to it.meal.carbs }
        val key = listOf(day, s.stats.count, s.stats.last, s.dayReadings, meals, DemoStore.version.value)
        if (key == reviewKey && s.review?.day == day) return
        if (key == pendingKey && reviewJob?.isActive == true) return
        reviewJob?.cancel()
        pendingKey = key
        _ui.update { if (it.review?.day == day) it else it.copy(review = null) } // another day's numbers
        reviewJob = viewModelScope.launch {
            val review = withContext(Dispatchers.Default) {
                models()?.let { reviewForecast(store, it, dayStart(day), dayStart(day.plusDays(1)) - 1, zone) }
            }
            reviewKey = key
            _ui.update { if (it.day == day) it.copy(review = review?.let { r -> DayReview(day, r) }) else it }
        }
    }

    /** The forecast alone, which also goes stale with time. */
    fun refreshForecast() {
        viewModelScope.launch {
            val own = withContext(Dispatchers.IO) { ownForecast() }
            _ui.update { it.copy(own = own) }
        }
    }

    /** A meal tried out before saving it; nothing is stored. Null without a usable model. */
    suspend fun tryMeal(ts: Long, carbs: Double): PersonalForecast? = withContext(Dispatchers.IO) {
        models()?.let { personalForecast(store, it, zone, typed = ForecastMeal(ts, carbs)) }
    }

    fun setNearRange(near: Boolean) = _ui.update { it.copy(nearRange = near) }

    fun refreshAll() {
        viewModelScope.launch {
            val s = _ui.value
            val now = System.currentTimeMillis()
            val next = withContext(Dispatchers.IO) {
                val from = dayStart(s.day)
                val to = dayStart(s.day.plusDays(1)) - 1
                val rangeFrom = dayStart(LocalDate.now().minusDays((s.rangeDays - 1).toLong()))
                val analysis = db.meals(rangeFrom, now + DAY_MS).map { analyze(it, now) }
                val ids = analysis.map { it.meal.id }.toSet()
                var slots = s.slots.filterKeys { it in ids }
                if (slots.isEmpty() && s.slots.isEmpty()) {
                    slots = analysis.filter { it.response.delta != null && it.response.baseline != null && !it.inProgress }
                        .sortedByDescending { it.response.delta }.take(3).mapIndexed { i, r -> r.meal.id to i }.toMap()
                }
                val latest = db.latestReading()
                s.copy(
                    loaded = true,
                    demo = DemoStore.info(ctx),
                    own = ownForecast(),
                    dayReadings = db.readings(from - 30 * MIN_MS, to + 30 * MIN_MS),
                    dayMeals = db.meals(from, to).map { analyze(it, now) },
                    analysis = analysis,
                    slots = slots,
                    latest = latest,
                    stats = db.readingStats(),
                    titles = db.recentTitles(),
                    status = SyncStatus(
                        hasCredentials = secure.hasCredentials, email = secure.email, mock = syncState.mock,
                        paused = syncState.paused, lastAttempt = syncState.lastAttempt, lastSuccess = syncState.lastSuccess,
                        lastError = syncState.lastError, region = syncState.region, patientName = syncState.patientName,
                        connections = syncState.connections, timeWarning = syncState.timeWarning,
                    ),
                )
            }
            if (next.day != _ui.value.day) return@launch // a newer load is on the way
            _ui.update { cur ->
                next.copy(
                    day = cur.day, rangeDays = cur.rangeDays, filter = cur.filter, sort = cur.sort, sortDesc = cur.sortDesc,
                    syncing = cur.syncing, message = cur.message, review = cur.review, nearRange = cur.nearRange,
                )
            }
            loadReview(_ui.value)
        }
    }

    fun setDay(d: LocalDate) {
        _ui.update { it.copy(day = d) }
        refreshAll()
    }

    fun setRange(days: Int) {
        _ui.update { it.copy(rangeDays = days) }
        refreshAll()
    }

    fun setFilter(q: String) = _ui.update { it.copy(filter = q) }

    fun setSort(k: SortKey) = _ui.update {
        if (it.sort == k) it.copy(sortDesc = !it.sortDesc) else it.copy(sort = k, sortDesc = k != SortKey.TITLE)
    }

    fun toggleSlot(id: Long) = _ui.update { s ->
        if (id in s.slots) s.copy(slots = s.slots - id)
        else {
            val free = (0 until MAX_SLOTS).firstOrNull { it !in s.slots.values }
            if (free == null) s.copy(message = "最多同時比較 $MAX_SLOTS 筆，請先取消一些") else s.copy(slots = s.slots + (id to free))
        }
    }

    fun consumeMessage() = _ui.update { it.copy(message = null) }

    private fun toast(msg: String) = _ui.update { it.copy(message = msg) }

    fun saveMeal(meal: Meal, newPhoto: Uri?, removePhoto: Boolean, onDone: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val old = if (meal.id != 0L) db.meal(meal.id) else null
                var photo = old?.photo
                if (newPhoto != null) {
                    val name = Photos.importFrom(ctx, newPhoto)
                    if (name != null) { Photos.delete(ctx, old?.photo); photo = name }
                } else if (removePhoto) {
                    Photos.delete(ctx, old?.photo); photo = null
                }
                db.saveMeal(meal.copy(photo = photo))
            }
            reviewKey = null; pendingKey = null // an earlier meal also changes later days
            _ui.update { it.copy(day = java.time.Instant.ofEpochMilli(meal.ts).atZone(zone).toLocalDate()) }
            refreshAll()
            onDone()
        }
    }

    fun deleteMeal(id: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                db.meal(id)?.let { Photos.delete(ctx, it.photo) }
                db.deleteMeal(id)
            }
            reviewKey = null; pendingKey = null
            _ui.update { it.copy(slots = it.slots - id) }
            refreshAll()
        }
    }

    fun syncNow() {
        if (_ui.value.syncing) return
        _ui.update { it.copy(syncing = true) }
        viewModelScope.launch {
            val ok = SyncRunner.run(ctx, manual = true)
            _ui.update { it.copy(syncing = false) }
            toast(if (ok) "同步完成" else "同步失敗：${syncState.lastError ?: "未知錯誤"}")
            refreshAll()
        }
    }

    fun saveCredentials(email: String, password: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                secure.email = email.trim()
                if (password.isNotEmpty()) secure.password = password
                secure.save(null) // new account → new session and region
                syncState.prefs.edit().remove("region").apply()
            }
            syncNow()
        }
    }

    fun setMock(on: Boolean) {
        syncState.mock = on
        refreshAll()
    }

    fun importDemo(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            toast(withContext(Dispatchers.IO) { DemoStore.import(ctx, uris) }) // a successful import also refreshes
        }
    }

    fun clearDemo() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { DemoStore.clear(ctx) }
            toast("已移除預測模型檔案")
        }
    }

    fun importCsv(uri: Uri) {
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    val text = ctx.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() } ?: error("讀不到檔案")
                    val parsed = parseLibreViewCsv(text, zone)
                    if (parsed.readings.isEmpty()) error("檔案裡沒有找到血糖資料，請確認是 LibreView 匯出的 CSV")
                    val (ins, skip) = db.insertCsvReadings(parsed.readings)
                    "匯入完成：新增 $ins 筆，略過 $skip 筆（${fmtDateTime(parsed.readings.first().ts)} – ${fmtDateTime(parsed.readings.last().ts)}，${parsed.unit}，${parsed.dateOrder}）"
                }.getOrElse { "匯入失敗：${it.message}" }
            }
            toast(msg)
            refreshAll()
        }
    }

    fun exportMeals(uri: Uri) = export(uri) {
        val now = System.currentTimeMillis()
        val meals = db.meals(0, Long.MAX_VALUE).map { it to analyze(it, now).response }
        mealsCsv(meals, zone) to "${meals.size} 筆飲食紀錄"
    }

    fun exportReadings(uri: Uri) = export(uri) {
        val readings = db.readings(0, Long.MAX_VALUE)
        readingsCsv(readings, zone) to "${readings.size} 筆血糖讀值"
    }

    /** [build] gives the file's text and what is in it, for the message. */
    private fun export(uri: Uri, build: () -> Pair<String, String>) {
        viewModelScope.launch {
            toast(
                withContext(Dispatchers.IO) {
                    runCatching {
                        val (text, what) = build()
                        // "wt": the picker may give an existing, longer file.
                        ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: error("無法寫入檔案")
                        "已匯出 $what"
                    }.getOrElse { "匯出失敗：${it.message}" }
                },
            )
        }
    }
}
