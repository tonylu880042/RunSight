package com.runsight.console.presentation

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.runsight.console.R
import com.runsight.console.domain.OnboardingCue
import com.runsight.console.domain.RailCue
import com.runsight.console.domain.Issue
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.runsight.console.domain.CoachingAdvice
import java.util.Locale

// The current zh-TW right-step recording says stride length instead of step time.
// Re-enable after a reviewed replacement. Keep the source recording untouched.
internal fun useRecordedVoice(id: String, chinese: Boolean) =
    !(chinese && id == "coach_long_step_right")

interface CoachVoice {
    fun recovery(issue: Issue, started: () -> Unit)
    fun speak(advice: CoachingAdvice, started: () -> Unit)
    fun speak(cue: RailCue, started: () -> Unit)
    fun speak(cue: OnboardingCue, started: () -> Unit = {})
    fun cancel()
    fun release()
}

/**
 * 優先播放預錄的 Gemini Fenrir 教練語音（`assets/voice/<locale>/<clipId>.m4a`），
 * 找不到對應音檔或播放失敗時自動退回系統 `TextToSpeech`。
 * 播報期間會向系統請求短暫 AudioFocus（壓低背景音樂），結束或取消時釋放。
 */
class AndroidCoachVoice(context: Context) : CoachVoice {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val speechAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var player: MediaPlayer? = null
    private var focusRequest: AudioFocusRequest? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val main = Handler(Looper.getMainLooper())
    private var sequence = 0L
    private var pending: String? = null
    private var onStarted: (() -> Unit)? = null
    private var released = false
    private val chinese get() = appContext.resources.configuration.locales[0].language == "zh"

    override fun recovery(issue: Issue, started: () -> Unit) =
        play(null, appContext.getString(recoveryText(issue)), started)

    override fun speak(advice: CoachingAdvice, started: () -> Unit) =
        play(adviceClipId(advice), appContext.adviceText(advice), started)

    override fun speak(cue: RailCue, started: () -> Unit) {
        val res = when (cue) {
            RailCue.SINGLE -> R.string.coach_rail_single
            RailCue.BOTH -> R.string.coach_rail_both
            RailCue.SUSTAINED -> R.string.coach_rail_sustained
            RailCue.RECOVERY -> R.string.coach_rail_recovery
        }
        play(cue.clipId, appContext.getString(res), started)
    }

    override fun speak(cue: OnboardingCue, started: () -> Unit) {
        val res = when (cue) {
            OnboardingCue.WELCOME -> R.string.coach_welcome
            OnboardingCue.CAMERA_CHECK -> R.string.coach_onboarding_camera
            OnboardingCue.WALKING_WARMUP -> R.string.coach_onboarding_walk
            OnboardingCue.BASELINE_START -> R.string.coach_onboarding_baseline
            OnboardingCue.GUARDING_READY -> R.string.coach_onboarding_guarding
            OnboardingCue.STEADY_FORM -> R.string.coach_onboarding_steady
        }
        play(cue.clipId, appContext.getString(res), started)
    }

    private fun play(id: String?, text: String, started: () -> Unit) {
        if (released) return
        cancel()
        onStarted = started
        val token = sequence
        main.postDelayed({ if (token == sequence && onStarted != null) cancel() }, 5_000)
        if (id == null || !useRecordedVoice(id, chinese)) return fallback(text)
        val folder = if (chinese) "zh-rTW" else "en"
        try {
            val mp = MediaPlayer()
            player = mp
            mp.setAudioAttributes(speechAttributes)
            appContext.assets.openFd("voice/$folder/$id.m4a").use {
                mp.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            mp.setOnCompletionListener {
                if (player === mp) {
                    releasePlayer()
                    abandonAudioFocus()
                }
            }
            mp.setOnErrorListener { _, what, extra ->
                if (player === mp) {
                    Log.w(TAG, "Audio error $id ($what/$extra)")
                    failClip(text)
                }
                true
            }
            mp.setOnPreparedListener {
                if (player === mp && requestAudioFocus()) {
                    try {
                        mp.start()
                        notifyStarted()
                    } catch (_: IllegalStateException) {
                        failClip(text)
                    }
                } else if (player === mp) cancel()
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "Unavailable clip $folder/$id, using system speech: ${e.message}")
            failClip(text)
        }
    }

    private fun notifyStarted() {
        onStarted?.invoke()
        onStarted = null
    }

    private fun failClip(text: String) {
        releasePlayer()
        abandonAudioFocus()
        // Never repeat a phrase if playback failed halfway through.
        if (onStarted != null) fallback(text)
    }

    override fun cancel() {
        sequence++
        pending = null
        onStarted = null
        releasePlayer()
        tts?.stop()
        abandonAudioFocus()
    }

    override fun release() {
        released = true
        cancel()
        tts?.shutdown()
        tts = null
        ttsReady = false
    }

    private fun fallback(text: String) {
        pending = text
        if (ttsReady) return sayPending()
        if (tts != null) return
        tts = TextToSpeech(appContext) { status ->
            main.post {
                val engine = tts ?: return@post
                if (released) return@post
                val language = if (chinese) Locale.TAIWAN else Locale.US
                if (status != TextToSpeech.SUCCESS || engine.setLanguage(language) < 0) {
                    Log.w(TAG, "No speech engine for $language")
                    engine.shutdown()
                    tts = null
                    pending = null
                    return@post
                }
                engine.setAudioAttributes(speechAttributes)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) { main.post { if (id == sequence.toString()) notifyStarted() } }
                    override fun onDone(id: String?) { main.post { if (id == sequence.toString()) abandonAudioFocus() } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) = onDone(id)
                    override fun onError(id: String?, code: Int) = onDone(id)
                })
                ttsReady = true
                sayPending()
            }
        }
    }

    private fun sayPending() {
        val text = pending ?: return
        pending = null
        if (!requestAudioFocus()) return
        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, sequence.toString()) != TextToSpeech.SUCCESS)
            abandonAudioFocus()
    }

    private fun requestAudioFocus(): Boolean {
        val am = audioManager ?: return false
        abandonAudioFocus()
        val token = sequence
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(speechAttributes)
            .setOnAudioFocusChangeListener({ change ->
                if (change < 0 && token == sequence) cancel()
            }, main)
            .build()
        if (am.requestAudioFocus(req) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focusRequest = req
        return true
    }

    private fun abandonAudioFocus() {
        val req = focusRequest ?: return
        focusRequest = null
        audioManager?.abandonAudioFocusRequest(req)
    }

    private fun releasePlayer() {
        val mp = player ?: return
        player = null
        try {
            mp.release()
        } catch (_: Exception) {}
    }

    private companion object {
        const val TAG = "CoachVoice"
    }
}
