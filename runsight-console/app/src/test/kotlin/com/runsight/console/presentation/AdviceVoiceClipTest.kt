package com.runsight.console.presentation

import com.runsight.console.domain.CoachingAdvice
import com.runsight.console.domain.Issue
import com.runsight.console.domain.Side
import com.runsight.console.domain.OnboardingCue
import com.runsight.console.domain.RailCue
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdviceVoiceClipTest {
    @Test fun onlyUnapprovedRecordingFallsBackToText() {
        assertTrue(!useRecordedVoice("coach_long_step_right", true))
        assertTrue(useRecordedVoice("coach_long_step_right", false))
        assertTrue(useRecordedVoice("coach_long_step_left", true))
        for (cue in RailCue.entries) assertTrue(useRecordedVoice(cue.clipId, false))
    }

    @Test fun railTextAndIdsMatchTheVoiceManifest() {
        val clips = JSONObject(File("../../docs/coach_voice_manifest_v1.json").readText()).getJSONArray("clips")
        for ((locale, dir) in listOf("en-US" to "values", "zh-TW" to "values-zh-rTW")) {
            val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File("src/main/res/$dir/strings.xml")).getElementsByTagName("string")
            val resources = (0 until xml.length).map { xml.item(it) }
                .associate { it.attributes.getNamedItem("name").nodeValue to it.textContent }
            val rail = (0 until clips.length()).map { clips.getJSONObject(it) }
                .filter { it.getString("locale") == locale && it.getString("group") == "rail" }
            assertEquals(RailCue.entries.map { it.clipId }.toSet(), rail.map { it.getString("id") }.toSet())
            for (item in rail) assertEquals(item.getString("spoken_text"), resources[item.getString("id")])
        }
    }

    @Test fun onboardingTextAndIdsMatchTheVoiceManifest() {
        val clips = JSONObject(File("../../docs/coach_voice_manifest_onboarding_v1.json").readText()).getJSONArray("clips")
        for ((locale, dir) in listOf("en-US" to "values", "zh-TW" to "values-zh-rTW")) {
            val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File("src/main/res/$dir/strings.xml")).getElementsByTagName("string")
            val resources = (0 until xml.length).map { xml.item(it) }
                .associate { it.attributes.getNamedItem("name").nodeValue to it.textContent }
            val onboarding = (0 until clips.length()).map { clips.getJSONObject(it) }
                .filter { it.getString("locale") == locale && it.getString("group") == "onboarding" }
            assertEquals(OnboardingCue.entries.map { it.clipId }.toSet(), onboarding.map { it.getString("id") }.toSet())
            for (item in onboarding) {
                assertEquals(item.getString("spoken_text"), resources[item.getString("id")]?.replace("\\'", "'"))
            }
        }
    }


    private fun advice(
        issue: Issue,
        fromSpeed: Double = 10.0,
        fromIncline: Double = 1.0,
        targetSpeed: Double? = null,
        targetIncline: Double? = null,
        direction: Int = 0,
        side: Side? = null,
        usesContactTime: Boolean = false,
        slowJog: Boolean = false,
    ) = CoachingAdvice(
        issue = issue,
        issuedAtMs = 0L,
        fromSpeedKmh = fromSpeed,
        fromInclinePct = fromIncline,
        targetSpeedKmh = targetSpeed,
        targetInclinePct = targetIncline,
        direction = direction,
        side = side,
        usesContactTime = usesContactTime,
        slowJog = slowJog,
    )

    @Test
    fun mapsAllDefaultCoachingCuesToClipIds() {
        assertEquals("coach_fatigue", adviceClipId(advice(Issue.FORM_FATIGUE, targetSpeed = 9.5)))
        assertEquals("coach_pelvic_drop", adviceClipId(advice(Issue.PELVIC_DROP, targetSpeed = 9.5)))
        assertEquals("coach_drop_left_support", adviceClipId(advice(Issue.PELVIC_DROP, targetSpeed = 9.5, side = Side.LEFT)))
        assertEquals("coach_drop_right_support", adviceClipId(advice(Issue.PELVIC_DROP, targetSpeed = 9.5, side = Side.RIGHT)))
        assertEquals("coach_check_side", adviceClipId(advice(Issue.CHECK_SIDE_VIEW)))
        assertEquals("coach_overstride", adviceClipId(advice(Issue.OVERSTRIDE)))
        assertEquals("coach_cadence_low", adviceClipId(advice(Issue.CADENCE_LOW, slowJog = false)))
        assertEquals("coach_jog_rhythm", adviceClipId(advice(Issue.CADENCE_LOW, slowJog = true)))
        assertEquals("coach_bounce", adviceClipId(advice(Issue.VERTICAL_OSCILLATION_HIGH, targetIncline = 2.0)))
        assertEquals("coach_lean_forward", adviceClipId(advice(Issue.TRUNK_LEAN, direction = 1)))
        assertEquals("coach_lean_back", adviceClipId(advice(Issue.TRUNK_LEAN, direction = -1)))
        assertEquals("coach_belt_forward", adviceClipId(advice(Issue.BELT_DRIFT, direction = 1)))
        assertEquals("coach_belt_back", adviceClipId(advice(Issue.BELT_DRIFT, direction = -1)))
        assertEquals("coach_asymmetry", adviceClipId(advice(Issue.ASYMMETRY)))
        assertEquals("coach_long_contact_left", adviceClipId(advice(Issue.ASYMMETRY, side = Side.LEFT, usesContactTime = true)))
        assertEquals("coach_long_contact_right", adviceClipId(advice(Issue.ASYMMETRY, side = Side.RIGHT, usesContactTime = true)))
        assertEquals("coach_long_step_left", adviceClipId(advice(Issue.ASYMMETRY, side = Side.LEFT, usesContactTime = false)))
        assertEquals("coach_long_step_right", adviceClipId(advice(Issue.ASYMMETRY, side = Side.RIGHT, usesContactTime = false)))
    }

    @Test
    fun mapsTrainModeCuesToDedicatedClipIds() {
        assertEquals("coach_fatigue_train", adviceClipId(advice(Issue.FORM_FATIGUE, targetSpeed = null)))
        assertEquals("coach_pelvic_drop_train", adviceClipId(advice(Issue.PELVIC_DROP, targetSpeed = null)))
        assertEquals("coach_drop_left_support_train", adviceClipId(advice(Issue.PELVIC_DROP, targetSpeed = null, side = Side.LEFT)))
        assertEquals("coach_drop_right_support_train", adviceClipId(advice(Issue.PELVIC_DROP, targetSpeed = null, side = Side.RIGHT)))
        assertEquals("coach_bounce_train", adviceClipId(advice(Issue.VERTICAL_OSCILLATION_HIGH, targetIncline = null)))
    }

    @Test
    fun fallsBackToDynamicTtsWhenDeltaDiffersFromDefault() {
        assertNull(adviceClipId(advice(Issue.FORM_FATIGUE, fromSpeed = 10.0, targetSpeed = 9.0)))
        assertNull(adviceClipId(advice(Issue.PELVIC_DROP, fromSpeed = 10.0, targetSpeed = 9.0, side = Side.LEFT)))
        assertNull(adviceClipId(advice(Issue.VERTICAL_OSCILLATION_HIGH, fromIncline = 1.0, targetIncline = 3.0)))
    }

    @Test
    fun everyEnglishVoiceClipAssetExistsAndIsNonEmpty() {
        val allClipIds = listOf(
            adviceClipId(advice(Issue.FORM_FATIGUE, targetSpeed = 9.5)),
            adviceClipId(advice(Issue.PELVIC_DROP, targetSpeed = 9.5)),
            adviceClipId(advice(Issue.PELVIC_DROP, targetSpeed = 9.5, side = Side.LEFT)),
            adviceClipId(advice(Issue.PELVIC_DROP, targetSpeed = 9.5, side = Side.RIGHT)),
            adviceClipId(advice(Issue.CHECK_SIDE_VIEW)),
            adviceClipId(advice(Issue.OVERSTRIDE)),
            adviceClipId(advice(Issue.CADENCE_LOW, slowJog = false)),
            adviceClipId(advice(Issue.CADENCE_LOW, slowJog = true)),
            adviceClipId(advice(Issue.VERTICAL_OSCILLATION_HIGH, targetIncline = 2.0)),
            adviceClipId(advice(Issue.TRUNK_LEAN, direction = 1)),
            adviceClipId(advice(Issue.TRUNK_LEAN, direction = -1)),
            adviceClipId(advice(Issue.BELT_DRIFT, direction = 1)),
            adviceClipId(advice(Issue.BELT_DRIFT, direction = -1)),
            adviceClipId(advice(Issue.ASYMMETRY)),
            adviceClipId(advice(Issue.ASYMMETRY, side = Side.LEFT, usesContactTime = true)),
            adviceClipId(advice(Issue.ASYMMETRY, side = Side.RIGHT, usesContactTime = true)),
            adviceClipId(advice(Issue.ASYMMETRY, side = Side.LEFT, usesContactTime = false)),
            adviceClipId(advice(Issue.ASYMMETRY, side = Side.RIGHT, usesContactTime = false)),
        ).map { requireNotNull(it) }

        val railClipIds = RailCue.entries.map { it.clipId }

        val trainClipIds = listOf(
            "coach_fatigue_train",
            "coach_pelvic_drop_train",
            "coach_drop_left_support_train",
            "coach_drop_right_support_train",
            "coach_bounce_train",
        )

        val onboardingClipIds = OnboardingCue.entries.map { it.clipId }

        val voiceRoot = File("src/main/assets/voice")
        for (clipId in allClipIds + railClipIds + trainClipIds + onboardingClipIds) {
            val enFile = File(voiceRoot, "en/$clipId.m4a")
            assertTrue(enFile.isFile && enFile.length() > 1024, "Missing or empty English clip: ${enFile.path}")
        }
        for (clipId in onboardingClipIds) {
            val zhFile = File(voiceRoot, "zh-rTW/$clipId.m4a")
            assertTrue(zhFile.isFile && zhFile.length() > 1024, "Missing or empty zh-rTW clip: ${zhFile.path}")
        }
    }
}
