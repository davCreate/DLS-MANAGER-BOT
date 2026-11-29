package com.dlsautopilot.core

import com.dlsautopilot.core.image.Color
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.vision.ButtonLabelKeywords
import com.dlsautopilot.core.vision.HudText
import com.dlsautopilot.core.vision.MinimapAnalyzer
import com.dlsautopilot.core.vision.PossessionClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PossessionClassifierTest {
    private val clf = PossessionClassifier.fromResource()

    // Atlas coordinates of the B button (measured on the dataset, docs/VISION.md).
    private fun classifyAtlas(name: String) =
        clf.classifyPatch(clf.extractPatch(TestImages.load(name), 189.5f, 75.5f, 55.3f), 0L)

    // Labels from the episode's hud.hold / hud.lost fields (AutoDLS detector output, not ground truth).
    @Test fun frame100_isTheirs() = assertEquals(Possession.THEIRS, classifyAtlas("atlas_100.png").estimate.possession)
    @Test fun frame800_isOurs() = assertEquals(Possession.OURS, classifyAtlas("atlas_800.png").estimate.possession)
    @Test fun frame1600_isTheirs() = assertEquals(Possession.THEIRS, classifyAtlas("atlas_1600.png").estimate.possession)
    @Test fun frame2400_isOurs() = assertEquals(Possession.OURS, classifyAtlas("atlas_2400.png").estimate.possession)

    @Test fun flatPatch_isUnknown() {
        val r = clf.classifyPatch(FloatArray(40 * 16) { 120f }, 0L)
        assertEquals(Possession.UNKNOWN, r.estimate.possession)
        assertEquals(0f, r.estimate.confidence, 0f)
    }

    @Test fun keywords() {
        assertEquals(Possession.THEIRS, ButtonLabelKeywords.classify("PRESSURE"))
        assertEquals(Possession.OURS, ButtonLabelKeywords.classify("low kick"))
        assertEquals(Possession.UNKNOWN, ButtonLabelKeywords.classify("hello"))
    }
}

class MinimapAnalyzerTest {
    @Test fun blackImage_isInvalid() {
        val obs = MinimapAnalyzer().analyze(TestImages.filled(135, 197, Color.rgb(0, 0, 0)))
        assertFalse(obs.valid)
        assertNull(obs.ball)
    }

    @Test fun syntheticBall_isLocated() {
        val img = TestImages.filled(135, 197, TestImages.PITCH)
        TestImages.disc(img, 67, 50, 3, Color.rgb(230, 225, 130)) // ball in the opponent half
        val a = MinimapAnalyzer()
        val obs = a.analyze(img)
        assertTrue(obs.valid)
        val ball = assertNotNullAndGet(obs.ball)
        val expected = a.toPitch(67.5f, 50.5f)
        assertTrue("ball x ${ball.position.x}", abs(ball.position.x - expected.x) < 0.06f)
        assertTrue("ball y ${ball.position.y}", abs(ball.position.y - expected.y) < 0.06f)
        assertTrue(ball.position.y > 0.3f)
    }

    @Test fun syntheticTeams_becomeStableWithGoalkeeperVotes() {
        val a = MinimapAnalyzer()
        repeat(8) {
            val img = TestImages.filled(135, 197, TestImages.PITCH)
            val dark = Color.rgb(25, 25, 30)
            val yellow = Color.rgb(230, 210, 30)
            TestImages.disc(img, 67, 186, 4, dark)    // our goalkeeper near the bottom goal
            TestImages.disc(img, 40, 130, 4, dark)
            TestImages.disc(img, 95, 120, 4, dark)
            TestImages.disc(img, 67, 10, 4, yellow)   // their goalkeeper near the top goal
            TestImages.disc(img, 50, 70, 4, yellow)
            TestImages.disc(img, 85, 80, 4, yellow)
            a.analyze(img)
        }
        val img = TestImages.filled(135, 197, TestImages.PITCH)
        TestImages.disc(img, 67, 186, 4, Color.rgb(25, 25, 30))
        TestImages.disc(img, 67, 10, 4, Color.rgb(230, 210, 30))
        TestImages.disc(img, 40, 130, 4, Color.rgb(25, 25, 30))
        TestImages.disc(img, 50, 70, 4, Color.rgb(230, 210, 30))
        val obs = a.analyze(img)
        assertTrue("team model stable", obs.teamColorsStable)
        val ours = obs.players.filter { it.team == com.dlsautopilot.core.model.Team.OURS }
        assertTrue("our players are in the bottom half", ours.isNotEmpty() && ours.all { it.position.y < 0f })
    }

    @Test fun datasetFrame_minimapIsValid() {
        val atlas = TestImages.load("atlas_800.png")
        val obs = MinimapAnalyzer().analyze(TestImages.crop(atlas, 0, 0, 135, 197))
        assertTrue("pitch fraction ${obs.pitchFraction}", obs.valid)
        assertTrue("players found: ${obs.players.size}", obs.players.size >= 4)
    }

    private fun <T> assertNotNullAndGet(v: T?): T { assertNotNull(v); return v!! }
}

class HudTextTest {
    @Test fun score() {
        assertEquals(HudText.ParsedScore(2, 1), HudText.parseScore("ABC 2 - 1 XYZ"))
        assertEquals(HudText.ParsedScore(0, 3), HudText.parseScore("O-3"))
        assertNull(HudText.parseScore("1-0 2-2"))
        assertNull(HudText.parseScore("no score"))
    }

    @Test fun clock() {
        assertEquals(45 * 60 + 12, HudText.parseClock("45:12"))
        assertNull(HudText.parseClock("abc"))
    }

    @Test fun cues() {
        assertTrue(HudText.Cue.HALF_TIME in HudText.cues("HALF TIME"))
        assertTrue(HudText.Cue.FULL_TIME in HudText.cues("Full Time"))
    }
}
