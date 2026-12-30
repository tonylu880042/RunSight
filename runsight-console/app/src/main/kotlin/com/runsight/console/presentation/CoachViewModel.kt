package com.runsight.console.presentation

import android.os.SystemClock
import com.runsight.console.domain.OnboardingCue
import com.runsight.console.domain.RailCue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.runsight.console.domain.Issue
import com.runsight.console.domain.CoachingAdvice
import com.runsight.console.domain.CoachingMode
import com.runsight.console.domain.CoachingOutput
import com.runsight.console.domain.reliable
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.transformLatest
import com.runsight.console.domain.GaitMetrics
import com.runsight.console.domain.GaitMode
import com.runsight.console.domain.GaitRepository
import com.runsight.console.domain.GaitStep
import com.runsight.console.domain.GenerateCoachingAdviceUseCase
import com.runsight.console.domain.Peer
import com.runsight.console.domain.RunningEconomy
import com.runsight.console.domain.SessionPhase
import com.runsight.console.domain.TreadmillFeed
import com.runsight.console.domain.TreadmillLink
import com.runsight.console.domain.TreadmillRepository
import com.runsight.console.domain.TreadmillState
import com.runsight.console.domain.calculateRunningEconomy
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CoachUi(
    val link: TreadmillLink = TreadmillLink.CONNECTING,
    val treadmill: TreadmillState? = null,
    val peer: Peer? = null,
    val metrics: GaitMetrics? = null,
    val coaching: CoachingOutput = CoachingOutput(SessionPhase.IDLE, null, false),
    /** null = 沒有建議或建議沒有機台目標。 */
    val adviceMet: Boolean? = null,
    val economy: RunningEconomy? = null,
    /** 最近幾步與 Console 收到的時間（ms），供落點波紋淡出。 */
    val steps: List<Pair<GaitStep, Long>> = emptyList(),
    /** 是否連上雲端中繼。 */
    val online: Boolean = true,
    /** 教練模式：GUARD（含降速／升坡保護）或 TRAIN（純跑姿修正）。 */
    val coachingMode: CoachingMode = CoachingMode.GUARD,
)

sealed interface CoachEvent {
    data object CancelSpeech : CoachEvent
    data class Speak(val advice: CoachingAdvice) : CoachEvent
    data class Rail(val cue: RailCue) : CoachEvent
    data class Recovery(val issue: Issue) : CoachEvent
    data class Onboarding(val cue: OnboardingCue) : CoachEvent
    data object Chime : CoachEvent
}

class CoachViewModel(private val treadmill: TreadmillRepository, private val gait: GaitRepository) : ViewModel() {

    val pairUri get() = gait.pairUri

    private var coach = GenerateCoachingAdviceUseCase(awaitAudioStart = true)
    private var lastMetrics: GaitMetrics? = null
    private var lastRecovery: Issue? = null
    private var lastRail: RailCue? = null
    private var lastOnboarding: OnboardingCue? = null
    fun voiceStarted(cue: RailCue?) = coach.voiceStarted(SystemClock.elapsedRealtime(), cue)

    private var lastAdvice: CoachingAdvice? = null

    // 手機進背景可能完全停止送幀。逾時只發一次，不重複使用舊讀值。
    @OptIn(ExperimentalCoroutinesApi::class)
    private val measurements = gait.metrics.transformLatest { m ->
        emit(m)
        delay(600)
        emit(m.copy(confidence = 0.0, setup = null))
    }
    private var lastFeed: TreadmillFeed? = null
    private var lastPhase: SessionPhase? = null
    private var wasMet = false
    private val clearedAtMs = MutableStateFlow(0L)
    private val _coachingMode = MutableStateFlow(CoachingMode.GUARD)

    fun toggleCoachingMode() {
        _coachingMode.value = if (_coachingMode.value == CoachingMode.GUARD) CoachingMode.TRAIN else CoachingMode.GUARD
    }

    private val _events = MutableSharedFlow<CoachEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<CoachEvent> = _events

    private val recentSteps = gait.steps
        .map { it to System.currentTimeMillis() }
        .runningFold(emptyList<Pair<GaitStep, Long>>()) { acc, s -> (acc + s).takeLast(6) }
        .combine(clearedAtMs) { list, cleared -> list.filter { it.second > cleared } }

    val ui: StateFlow<CoachUi> = combine(
        treadmill.feed,
        measurements.onStart<GaitMetrics?> { emit(null) },
        combine(gait.peer, gait.online) { p, o -> p to o },
        recentSteps,
        _coachingMode,
    ) { feed, m, (peer, online), steps, coachingMode ->
        val t = feed.state
        val now = System.currentTimeMillis()
        val previous = lastMetrics
        val fresh = m != null && m !== previous
        val changed = previous != null && m != null && (m.camera.changedFrom(previous.camera) ||
            m.camera.conflicted != previous.camera.conflicted)
        if (changed || (fresh && (peer == null || !m.camera.runnerLocked || m.confidence < 0.5))) clearedAtMs.value = now
        lastMetrics = m
        val visible = m?.takeIf { peer != null }?.reliable()
        val clock = SystemClock.elapsedRealtime()
        val out = when {
            t == null -> {
                coach = GenerateCoachingAdviceUseCase(awaitAudioStart = true)
                CoachingOutput(SessionPhase.IDLE, null, false)
            }
            !online || peer == null || m == null -> coach(NO_GAIT, t, clock, coachingMode)
            else -> coach(if (fresh) m else null, t, clock, coachingMode)
        }
        if ((lastRecovery != null && lastRecovery != out.activeRecovery) ||
            (lastRail != null && lastRail != out.activeRailSpeech) ||
            (lastOnboarding != null && lastOnboarding != out.activeOnboardingSpeech &&
                !out.speak && out.railSpeech == null && out.recoverySpeech == null) ||
            (lastRail == null && lastAdvice != null && lastAdvice != out.advice)) {
            _events.tryEmit(CoachEvent.CancelSpeech)
        }
        lastRecovery = out.activeRecovery
        lastRail = out.activeRailSpeech
        lastOnboarding = out.activeOnboardingSpeech
        lastAdvice = out.advice

        // 跑步機（1 Hz）與階段變化轉給手機；metrics 10 Hz 觸發的重算不重送。
        if (feed !== lastFeed && t != null) viewModelScope.launch { gait.send(t) }
        lastFeed = feed
        if (out.phase != lastPhase) viewModelScope.launch { gait.send(out.phase) }
        lastPhase = out.phase

        val met = t?.let { out.advice?.isMetBy(it) }
        out.recoverySpeech?.let { _events.tryEmit(CoachEvent.Recovery(it)) }
        out.railSpeech?.let { _events.tryEmit(CoachEvent.Rail(it)) }
        if (out.speak) _events.tryEmit(CoachEvent.Speak(out.advice!!))
        out.onboardingSpeech?.let { _events.tryEmit(CoachEvent.Onboarding(it)) }
        if (met == true && !wasMet) _events.tryEmit(CoachEvent.Chime)
        wasMet = met == true

        CoachUi(
            link = feed.link,
            treadmill = t,
            peer = peer,
            metrics = visible,
            coaching = out,
            adviceMet = met,
            economy = if (t != null && visible != null) calculateRunningEconomy(visible, t) else null,
            steps = if (changed || visible?.pelvicTiltDeg == null) emptyList() else steps,
            online = online,
            coachingMode = coachingMode,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CoachUi())

    fun start() = treadmill.start()
    fun stop() = treadmill.stop()
    // 遙測約 1 Hz、跑帶與升降還要時間追上，所以 ± 以剛送出的目標累加，不然連按只會算一次。
    private var speedSent: Pair<Double, Long>? = null
    private var inclineSent: Pair<Double, Long>? = null

    fun setSpeed(kmh: Double) { speedSent = treadmill.setSpeedKmh(kmh)?.let { it to System.currentTimeMillis() } }
    fun setIncline(pct: Double) { inclineSent = treadmill.setInclinePct(pct)?.let { it to System.currentTimeMillis() } }
    fun nudgeSpeed(current: Double, delta: Double) = setSpeed(nudgeBase(current, speedSent, System.currentTimeMillis()) + delta)
    fun nudgeIncline(current: Double, delta: Double) = setIncline(nudgeBase(current, inclineSent, System.currentTimeMillis()) + delta)

    /** 換下一位跑者：清掉基準、建議與落點，並中斷正在播報的語音。 */
    fun nextPerson() {
        coach = GenerateCoachingAdviceUseCase(awaitAudioStart = true)
        lastMetrics = null
        if (lastAdvice != null || lastRail != null || lastRecovery != null || lastOnboarding != null) {
            lastRecovery = null
            lastRail = null
            lastOnboarding = null
            lastAdvice = null
            _events.tryEmit(CoachEvent.CancelSpeech)
        }
        wasMet = false
        _coachingMode.value = CoachingMode.GUARD
        clearedAtMs.value = System.currentTimeMillis()
    }

    internal companion object {
        // ponytail: 校正旋鈕。大跳檔（例如 6→14 km/h）跑帶加速超過這段時間，之後的 ± 會改用遙測值；
        // 實機若常見，改成「遙測追上目標前都用目標」。
        const val NUDGE_WINDOW_MS = 3_000L

        /** 上次送出的目標還新鮮（最後一次按後 NUDGE_WINDOW_MS 內）就用它，否則用機台回報值。 */
        fun nudgeBase(current: Double, sent: Pair<Double, Long>?, nowMs: Long): Double =
            sent?.takeIf { nowMs - it.second < NUDGE_WINDOW_MS }?.first ?: current

        private val NO_GAIT = GaitMetrics(null, null, null, null, null, confidence = 0.0, stepCount = 0, gaitMode = GaitMode.UNKNOWN)
    }
}
