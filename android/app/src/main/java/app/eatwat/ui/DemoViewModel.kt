package app.eatwat.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.eatwat.core.FoodEstimate
import app.eatwat.core.ReplayState
import app.eatwat.core.TypedMeal
import app.eatwat.core.estimateCarbs
import app.eatwat.core.replayStart
import app.eatwat.core.replayState
import app.eatwat.data.Demo
import app.eatwat.data.DemoStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DemoUi(
    val ready: Boolean = false,
    val canForecast: Boolean = false, // false for a model kind the app cannot run ("linear")
    val hasMealModel: Boolean = false,
    val source: String = "",
    val first: Long = 0,
    val last: Long = 0,
    val t: Long = 0, // requested time; the state's origin is the reading at or before it
    val state: ReplayState? = null,
    val playing: Boolean = false,
    val truth: Boolean = false,
    val preferMeal: Boolean = true,
    val eat: TypedMeal? = null,
    val food: FoodEstimate? = null,
)

/** Replays the imported recording. Never touches the user's database. */
class DemoViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow(DemoUi())
    val ui: StateFlow<DemoUi> = _ui

    private var demo: Demo? = null
    private var computeJob: Job? = null
    private var playJob: Job? = null

    init {
        viewModelScope.launch { DemoStore.version.collect { reload() } }
    }

    private suspend fun reload() {
        stop()
        val d = withContext(Dispatchers.IO) { DemoStore.load(getApplication<Application>()) }
        demo = d
        val rec = d?.recording
        if (d == null || rec == null) {
            _ui.value = DemoUi()
            return
        }
        _ui.value = DemoUi(
            ready = true, canForecast = d.model != null, hasMealModel = d.mealModel != null, source = rec.source,
            first = rec.readings.first().ts, last = rec.readings.last().ts, t = replayStart(rec),
        )
        compute()
    }

    private suspend fun stateAt(s: DemoUi): ReplayState? {
        val d = demo ?: return null
        val rec = d.recording ?: return null
        return withContext(Dispatchers.Default) { replayState(rec, d.model, d.mealModel, s.t, s.eat, s.preferMeal) }
    }

    /** Recomputes for the current settings; a newer call cancels an older one. */
    private fun compute() {
        computeJob?.cancel()
        computeJob = viewModelScope.launch {
            val s = _ui.value
            val state = stateAt(s) ?: return@launch
            _ui.update { if (it.t == s.t && it.eat == s.eat && it.preferMeal == s.preferMeal) it.copy(state = state) else it }
        }
    }

    fun seek(t: Long) {
        stop()
        _ui.update { it.copy(t = t.coerceIn(it.first, it.last)) }
        compute()
    }

    fun stop() {
        playJob?.cancel()
        playJob = null
        _ui.update { it.copy(playing = false) }
    }

    fun togglePlay() {
        if (playJob != null) return stop()
        computeJob?.cancel()
        _ui.update { it.copy(playing = true) }
        playJob = viewModelScope.launch {
            if (_ui.value.state?.next == null) {
                _ui.update { it.copy(t = it.first) }
                stateAt(_ui.value)?.let { st -> _ui.update { it.copy(state = st) } }
            }
            while (isActive) {
                val next = _ui.value.state?.next ?: break
                _ui.update { it.copy(t = next) }
                val st = stateAt(_ui.value) ?: break
                _ui.update { it.copy(state = st) }
                delay(600)
            }
            playJob = null
            _ui.update { it.copy(playing = false) }
        }
    }

    fun setTruth(on: Boolean) = _ui.update { it.copy(truth = on) }

    fun setPreferMeal(on: Boolean) {
        _ui.update { it.copy(preferMeal = on) }
        compute()
    }

    /** Typing pauses the replay, so the meal lands on the time shown. */
    fun estimate(text: String) {
        stop()
        _ui.update { it.copy(food = estimateCarbs(text)) }
    }

    /** A meal at the shown time. Only for this screen; nothing is stored. */
    fun eat(carbs: Double) {
        stop()
        val t = _ui.value.state?.t ?: return
        val grams = carbs.coerceIn(0.0, 500.0)
        _ui.update { it.copy(eat = if (grams > 0) TypedMeal(t, grams) else null) }
        compute()
    }

    fun clearMeal() {
        _ui.update { it.copy(eat = null) }
        compute()
    }
}
