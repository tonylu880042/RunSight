package com.runsight.console.presentation

import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.runsight.console.data.fitos.FitOsTreadmillRepository
import com.runsight.console.data.fitos.MockTreadmillRepository
import com.runsight.console.BuildConfig
import com.runsight.console.data.mock.MockGaitRepository
import com.runsight.console.data.relay.RelayGaitRepository
import com.runsight.designsystem.LocalClickSound
import com.runsight.designsystem.RunSightTheme
import com.ucare.fitosequipmentsdk.EquipmentSdkContract

class MainActivity : ComponentActivity() {

    private lateinit var voice: CoachVoice
    private val tone by lazy { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 機台螢幕：全螢幕 HUD，從邊緣滑動可暫時叫出系統列。
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        // FitOS API 5 注意事項 5：螢幕逾時 → onStop() 解綁 → 主機停下我們開動的跑帶，所以 HUD 常亮。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 優先播放預錄的 Fenrir 教練語音，找不到音檔時自動退回系統 TTS。
        voice = AndroidCoachVoice(applicationContext)
        val useFitOs = fitOsInstalled()

        setContent {
            val vm = viewModel {
                val treadmill = if (useFitOs) FitOsTreadmillRepository(applicationContext) else MockTreadmillRepository()
                // 中繼網址留空（-Prunsight.relayUrl=）→ 不用手機，步態用 Mock，方便展示 HUD。
                val relay = BuildConfig.RELAY_URL
                if (relay.isEmpty()) {
                    CoachViewModel(treadmill, MockGaitRepository(treadmill.feed))
                } else {
                    // 系統設定裡的裝置名稱（例如跑步機編號），沒設就用型號。
                    val name = Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL
                    val gait = RelayGaitRepository(relay, name)
                    CoachViewModel(treadmill, gait).also { it.addCloseable(gait) }
                }
            }
            val ui by vm.ui.collectAsStateWithLifecycle()
            LaunchedEffect(vm) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    vm.events.collect { e ->
                        when (e) {
                            CoachEvent.CancelSpeech -> voice.cancel()
                            is CoachEvent.Recovery -> voice.recovery(e.issue) { vm.voiceStarted(null) }
                            is CoachEvent.Speak -> voice.speak(e.advice) { vm.voiceStarted(null) }
                            is CoachEvent.Rail -> voice.speak(e.cue) { vm.voiceStarted(e.cue) }
                            is CoachEvent.Onboarding -> voice.speak(e.cue)
                            CoachEvent.Chime -> tone.startTone(ToneGenerator.TONE_PROP_ACK, 250)
                        }
                    }
                }
            }
            // ponytail: 按鍵音 40 ms，跟達標提示共用 ToneGenerator（音量 80）；健身房太吵就調 tone 的音量。
            CompositionLocalProvider(LocalClickSound provides { tone.startTone(ToneGenerator.TONE_PROP_BEEP, 40) }) {
                RunSightTheme { CoachScreen(ui, vm, onClose = ::finish) }
            }
        }
    }

    override fun onStop() {
        voice.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        voice.release()
        tone.release()
        super.onDestroy()
    }

    private fun fitOsInstalled() = try {
        packageManager.getPackageInfo(EquipmentSdkContract.HOST_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
