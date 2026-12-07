package com.dlsautopilot.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dlsautopilot.core.calibration.CalibrationProfile
import com.dlsautopilot.core.learning.ContextualModel
import com.dlsautopilot.core.learning.ErrorImprovementResult
import com.dlsautopilot.core.learning.EvaluatedDecision
import com.dlsautopilot.core.learning.LearningUpdate
import com.dlsautopilot.core.learning.MistakeType
import com.dlsautopilot.core.learning.OutcomeLabel
import com.dlsautopilot.core.learning.ParamChange
import com.dlsautopilot.core.learning.PitchZone
import com.dlsautopilot.core.learning.PressureLevel
import com.dlsautopilot.core.learning.SituationKey
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.policy.ManagerMentality
import com.dlsautopilot.core.policy.PolicyParams
import com.dlsautopilot.core.policy.SemanticButton
import com.dlsautopilot.core.policy.TacticalMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DataLayerTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() {
        db.close()
    }

    private fun update(shotHold: Int = 400) = LearningUpdate(
        params = PolicyParams(shotHoldMs = shotHold),
        changes = listOf(ParamChange("shotHoldMs", "320", "$shotHold", "test")),
        samplesUsed = 50, note = "n",
    )

    private fun ev(ts: Long) = EvaluatedDecision(
        ts = ts, mode = TacticalMode.ATTACK, moveX = 0.25f, moveY = -0.5f, button = SemanticButton.PASS,
        durationMs = 300, confidence = 0.8f, ballX = 0.1f, ballY = null, ballConf = 0.9f,
        possessionBefore = Possession.OURS, possessionConf = 0.7f, ballXAfter = null, ballYAfter = 0.3f,
        possessionAfter = Possession.LOOSE, scoreDeltaOurs = 1, scoreDeltaTheirs = null,
        outcome = OutcomeLabel.SUCCESS, reward = 0.5f, reason = "r", teammates = 3, opponents = 4,
    )

    @Test fun ensureBaselineCreatesSingleActiveBaselineAndIsIdempotent() {
        val repo = PolicyRepository(db)
        val b1 = repo.ensureBaseline()
        val b2 = repo.ensureBaseline()
        assertEquals(b1.id, b2.id)
        val all = repo.all()
        assertEquals(1, all.size)
        assertEquals("BASELINE", all[0].kind)
        assertTrue(all[0].active)
    }

    @Test fun appendAdaptiveActivateTrue() {
        val repo = PolicyRepository(db)
        val base = repo.ensureBaseline()
        val id = repo.appendAdaptive(base, update(), listOf(1L, 2L), null, activate = true)
        val all = repo.all()
        assertEquals(2, all.size)
        val ad = all.single { it.id == id }
        assertEquals("ADAPTIVE", ad.kind)
        assertEquals(base.id, ad.parentId)
        assertEquals(listOf(id), all.filter { it.active }.map { it.id })
        val baseAfter = all.single { it.id == base.id }
        assertEquals(base.paramsJson, baseAfter.paramsJson)
        assertEquals(400, repo.activeParams().shotHoldMs)
    }

    @Test fun appendAdaptiveActivateFalseKeepsBaselineActive() {
        val repo = PolicyRepository(db)
        val base = repo.ensureBaseline()
        val id = repo.appendAdaptive(base, update(), emptyList(), null, activate = false)
        assertEquals(base.id, repo.active().id)
        assertEquals(1, repo.all().count { it.active })
        assertNotEquals(base.id, id)
    }

    @Test fun switchToLeavesExactlyOneActive() {
        val repo = PolicyRepository(db)
        val base = repo.ensureBaseline()
        val a1 = repo.appendAdaptive(base, update(401), emptyList(), null, true)
        val a2 = repo.appendAdaptive(base.let { repo.active() }, update(402), emptyList(), null, false)
        repo.switchTo(a2)
        assertEquals(listOf(a2), repo.all().filter { it.active }.map { it.id })
        repo.switchTo(a1)
        assertEquals(listOf(a1), repo.all().filter { it.active }.map { it.id })
        assertEquals(a1, repo.all().single { it.version.endsWith("a1") }.id)
    }

    @Test fun restoreBaselinePreservesAdaptiveRows() {
        val repo = PolicyRepository(db)
        val base = repo.ensureBaseline()
        repo.appendAdaptive(base, update(), emptyList(), null, true)
        val restored = repo.restoreBaseline()
        assertEquals(base.id, restored.id)
        val all = repo.all()
        assertEquals(2, all.size)
        assertEquals(1, all.count { it.kind == "ADAPTIVE" })
        assertEquals(listOf(base.id), all.filter { it.active }.map { it.id })
        assertEquals(PolicyParams(), repo.activeParams())
    }

    @Test fun switchToUnknownIdThrows() {
        val repo = PolicyRepository(db)
        repo.ensureBaseline()
        val r = runCatching { repo.switchTo(9999) }
        assertTrue(r.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun decisionInsertCountPageAndForSession() {
        val d = db.decisions()
        val rows = listOf(
            ev(300).toEntity(1, 1, null), ev(100).toEntity(1, 1, "{}"),
            ev(200).toEntity(2, 1, null), ev(400).toEntity(1, 1, null),
        )
        d.insertAll(rows)
        assertEquals(4, d.count())
        val p = d.page(2, 1)
        assertEquals(listOf(100L, 200L), p.map { it.ts }) // id order, offset 1
        assertEquals(listOf(200L, 400L), d.page(2, 2).map { it.ts })
        assertEquals(listOf(100L, 300L, 400L), d.forSession(1).map { it.ts })
        assertEquals(listOf(200L), d.forSession(2).map { it.ts })
        assertTrue(d.forSession(99).isEmpty())
    }

    @Test fun decisionRoundTrip() {
        val e = ev(123)
        val ent = e.toEntity(7, 3, "{\"p\":1}")
        db.decisions().insertAll(listOf(ent))
        val back = db.decisions().forSession(7).single()
        assertEquals(7L, back.sessionId)
        assertEquals(3L, back.policyVersionId)
        assertEquals("{\"p\":1}", back.playersJson)
        assertNull(back.ballY)
        assertEquals(e, back.toEvaluated())
    }

    @Test fun calibrationRoundTrip() {
        val repo = CalibrationRepository(db)
        val p = CalibrationProfile.defaultFor(2400, 1080)
        repo.save(p)
        val loaded = repo.load(p.name)
        assertNotNull(loaded)
        assertEquals(p, loaded)
        assertEquals(listOf(p), repo.all())
        assertNull(repo.load("missing"))
    }

    @Test fun settingsPersistAcrossInstances() {
        SettingsRepository(ctx).update {
            it.copy(
                aggressiveness = 0.9f, debugMode = true, decisionHz = 99f, gamePackages = "a, b",
                managerMentality = ManagerMentality.ATTACKING, managerAutoAdvance = true,
            )
        }
        val s = SettingsRepository(ctx).settings.value
        assertEquals(0.9f, s.aggressiveness)
        assertTrue(s.debugMode)
        assertEquals(12f, s.decisionHz)
        assertEquals(listOf("a", "b"), s.packages())
        assertEquals(ManagerMentality.ATTACKING, s.managerMentality)
        assertTrue(s.managerAutoAdvance)
    }

    @Test fun errorImprovementPersistsContextualModel() {
        val repo = PolicyRepository(db)
        val base = repo.ensureBaseline()
        val sit = SituationKey(PitchZone.FINAL_THIRD, Possession.OURS, PressureLevel.PRESSURED)
        val model = ContextualModel().record(sit, TacticalMode.SHOOT, -1.5f, true)
            .record(sit, TacticalMode.SHOOT, -1.5f, true)
            .record(sit, TacticalMode.SHOOT, -1.5f, true)
        val res = ErrorImprovementResult(
            params = PolicyParams(shootMinY = 0.70f),
            model = model,
            changes = listOf(ParamChange("shootMinY", "0.62", "0.70", "bad shots")),
            mistakeCounts = mapOf(MistakeType.BAD_SHOT to 3),
            samplesUsed = 5,
            note = "fixed bad shots",
        )
        repo.appendErrorImprovement(base, res, listOf(1L), null, activate = true)
        val loadedModel = repo.activeContextualModel()
        assertTrue(loadedModel.penaltyFor(sit, TacticalMode.SHOOT) > 0.3f)
        assertEquals(0.70f, repo.activeParams().shootMinY, 1e-4f)
    }
}
