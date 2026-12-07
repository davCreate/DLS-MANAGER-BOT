package com.dlsautopilot.data

import android.content.Context
import com.dlsautopilot.core.calibration.CalibrationProfile
import com.dlsautopilot.core.learning.ContextualModel
import com.dlsautopilot.core.learning.ErrorImprovementResult
import com.dlsautopilot.core.learning.EvaluatedDecision
import com.dlsautopilot.core.learning.LearningUpdate
import com.dlsautopilot.core.learning.MistakeType
import com.dlsautopilot.core.policy.ManagerMentality
import com.dlsautopilot.core.policy.PolicyParams
import com.dlsautopilot.core.policy.UserTuning
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

val AppJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** User settings (small, synchronous): SharedPreferences-backed, exposed as a StateFlow. */
@Serializable
data class AppSettings(
    val aggressiveness: Float = 0.5f,
    val decisionHz: Float = 8f,
    val captureFps: Int = 10,
    val movementSensitivity: Float = 1f,
    val actionDurationMs: Int = 300,
    val confidenceThreshold: Float = 0.5f,
    val debugMode: Boolean = false,
    /** Processing height in px; frames are downscaled to this before analysis. */
    val processingHeight: Int = 720,
    /** Our team is shown on the right side of the scoreboard (swap OCR score sides). */
    val ourScoreOnRight: Boolean = false,
    val autoApplyAdaptiveUpdates: Boolean = true,
    val managerMentality: ManagerMentality = ManagerMentality.AUTO,
    val managerAutoAdvance: Boolean = false,
    val recordDebugScreenshots: Boolean = false,
    val activeCalibration: String = "",
    val wizardCompleted: Boolean = false,
    /** Check GitHub Releases for a newer version on app start (at most every 6 h). */
    val autoCheckUpdates: Boolean = true,
    val gamePackages: String = "com.firsttouchgames.dls7,com.firsttouchgames.dls",
) {
    fun tuning() = UserTuning(aggressiveness, movementSensitivity, actionDurationMs, confidenceThreshold)
    fun packages() = gamePackages.split(',').map { it.trim() }.filter { it.isNotEmpty() }
}

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings

    private fun load(): AppSettings = prefs.getString("json", null)?.let {
        runCatching { AppJson.decodeFromString<AppSettings>(it) }.getOrNull()
    } ?: AppSettings()

    fun update(f: (AppSettings) -> AppSettings) {
        val n = f(_settings.value).let {
            it.copy(
                aggressiveness = it.aggressiveness.coerceIn(0f, 1f),
                decisionHz = it.decisionHz.coerceIn(2f, 12f),
                captureFps = it.captureFps.coerceIn(4, 15),
                movementSensitivity = it.movementSensitivity.coerceIn(0.3f, 1f),
                actionDurationMs = it.actionDurationMs.coerceIn(100, 800),
                confidenceThreshold = it.confidenceThreshold.coerceIn(0.2f, 0.95f),
                processingHeight = it.processingHeight.coerceIn(360, 1080),
            )
        }
        _settings.value = n
        prefs.edit().putString("json", AppJson.encodeToString(n)).apply()
    }
}

class CalibrationRepository(private val db: AppDatabase) {
    fun save(p: CalibrationProfile) =
        db.calibrations().upsert(CalibrationEntity(p.name, AppJson.encodeToString(p), System.currentTimeMillis()))

    fun load(name: String): CalibrationProfile? = db.calibrations().get(name)?.let {
        runCatching { AppJson.decodeFromString<CalibrationProfile>(it.json) }.getOrNull()
    }

    fun all(): List<CalibrationProfile> = db.calibrations().all().mapNotNull {
        runCatching { AppJson.decodeFromString<CalibrationProfile>(it.json) }.getOrNull()
    }
}

/**
 * Policy versioning. Invariants:
 *  - exactly one BASELINE version exists, created on first use and never modified;
 *  - new versions are appended, never overwrite an existing row;
 *  - exactly one version is active; restoring the baseline only switches the active flag.
 */
class PolicyRepository(private val db: AppDatabase) {
    private val dao get() = db.policies()

    fun ensureBaseline(): PolicyVersionEntity {
        dao.baseline()?.let { b ->
            if (dao.active() == null) dao.switchTo(b.id)
            return b
        }
        val id = dao.insert(
            PolicyVersionEntity(
                modelId = "baseline-heuristic", version = "0.1.0", kind = "BASELINE", parentId = null,
                createdAt = System.currentTimeMillis(), paramsJson = AppJson.encodeToString(PolicyParams()),
                trainingConfigJson = "{}", datasetProvenance = "hand-tuned defaults (no training)",
                evaluationJson = null, compatibility = "core-api 1; minimap 135x197; pitch coords",
                changesJson = null, active = false, note = "Deterministic baseline. Immutable.",
            )
        )
        dao.switchTo(id)
        return dao.get(id)!!
    }

    fun active(): PolicyVersionEntity = dao.active() ?: ensureBaseline()

    fun activeParams(): PolicyParams = paramsOf(active())

    fun paramsOf(v: PolicyVersionEntity): PolicyParams =
        runCatching { AppJson.decodeFromString<PolicyParams>(v.paramsJson) }.getOrDefault(PolicyParams())

    fun activeContextualModel(): ContextualModel = contextualModelOf(active())

    fun contextualModelOf(v: PolicyVersionEntity): ContextualModel =
        runCatching { AppJson.decodeFromString<AdaptiveTrainingData>(v.trainingConfigJson).contextualModel }
            .getOrDefault(ContextualModel())

    fun all() = dao.all()

    fun switchTo(id: Long) {
        requireNotNull(dao.get(id)) { "no policy version $id" }
        dao.switchTo(id)
    }

    fun restoreBaseline(): PolicyVersionEntity {
        val b = ensureBaseline()
        dao.switchTo(b.id)
        return b
    }

    /** Appends an adaptive version derived from [parent]. Returns the new id; activates if [activate]. */
    fun appendAdaptive(parent: PolicyVersionEntity, update: LearningUpdate, sessionIds: List<Long>, metricsJson: String?, activate: Boolean): Long {
        val count = dao.all().count { it.kind == "ADAPTIVE" }
        val id = dao.insert(
            PolicyVersionEntity(
                modelId = "baseline-heuristic", version = "0.1.0-a${count + 1}", kind = "ADAPTIVE", parentId = parent.id,
                createdAt = System.currentTimeMillis(), paramsJson = AppJson.encodeToString(update.params),
                trainingConfigJson = AppJson.encodeToString(AdaptiveTrainingData("rule-based bounded parameter adaptation", update.samplesUsed)),
                datasetProvenance = "local experience, sessions ${sessionIds.joinToString(",")}",
                evaluationJson = metricsJson, compatibility = "core-api 1; minimap 135x197; pitch coords",
                changesJson = AppJson.encodeToString(update.changes), active = false, note = update.note,
            )
        )
        if (activate) dao.switchTo(id)
        return id
    }

    /** Appends an error-and-improvement version derived from [parent], preserving its [ContextualModel]. */
    fun appendErrorImprovement(
        parent: PolicyVersionEntity,
        result: ErrorImprovementResult,
        sessionIds: List<Long>,
        metricsJson: String?,
        activate: Boolean,
    ): Long {
        val count = dao.all().count { it.kind == "ERROR_IMPROVEMENT" || it.kind == "ADAPTIVE" }
        val id = dao.insert(
            PolicyVersionEntity(
                modelId = "manager-error-improvement", version = "0.2.0-e${count + 1}", kind = "ERROR_IMPROVEMENT", parentId = parent.id,
                createdAt = System.currentTimeMillis(), paramsJson = AppJson.encodeToString(result.params),
                trainingConfigJson = AppJson.encodeToString(
                    AdaptiveTrainingData("error-and-improvement + contextual bandit", result.samplesUsed, result.model, result.mistakeCounts)
                ),
                datasetProvenance = "local experience, sessions ${sessionIds.joinToString(",")}",
                evaluationJson = metricsJson, compatibility = "core-api 2; minimap 135x197; pitch coords",
                changesJson = AppJson.encodeToString(result.changes), active = false, note = result.note,
            )
        )
        if (activate) dao.switchTo(id)
        return id
    }
}

@Serializable
data class AdaptiveTrainingData(
    val method: String = "",
    val samples: Int = 0,
    val contextualModel: ContextualModel = ContextualModel(),
    val mistakeCounts: Map<MistakeType, Int> = emptyMap(),
)

fun EvaluatedDecision.toEntity(sessionId: Long, policyId: Long, playersJson: String?) = DecisionEntity(
    sessionId = sessionId, policyVersionId = policyId, ts = ts, mode = mode.name, moveX = moveX, moveY = moveY,
    button = button.name, durationMs = durationMs, confidence = confidence, ballX = ballX, ballY = ballY, ballConf = ballConf,
    possessionBefore = possessionBefore.name, possessionConf = possessionConf, ballXAfter = ballXAfter, ballYAfter = ballYAfter,
    possessionAfter = possessionAfter.name, scoreDeltaOurs = scoreDeltaOurs, scoreDeltaTheirs = scoreDeltaTheirs,
    outcome = outcome.name, reward = reward, reason = reason, teammates = teammates, opponents = opponents, playersJson = playersJson,
)

fun DecisionEntity.toEvaluated() = EvaluatedDecision(
    ts = ts, mode = com.dlsautopilot.core.policy.TacticalMode.valueOf(mode), moveX = moveX, moveY = moveY,
    button = com.dlsautopilot.core.policy.SemanticButton.valueOf(button), durationMs = durationMs, confidence = confidence,
    ballX = ballX, ballY = ballY, ballConf = ballConf,
    possessionBefore = com.dlsautopilot.core.model.Possession.valueOf(possessionBefore), possessionConf = possessionConf,
    ballXAfter = ballXAfter, ballYAfter = ballYAfter,
    possessionAfter = com.dlsautopilot.core.model.Possession.valueOf(possessionAfter),
    scoreDeltaOurs = scoreDeltaOurs, scoreDeltaTheirs = scoreDeltaTheirs,
    outcome = com.dlsautopilot.core.learning.OutcomeLabel.valueOf(outcome), reward = reward, reason = reason,
    teammates = teammates, opponents = opponents,
)
