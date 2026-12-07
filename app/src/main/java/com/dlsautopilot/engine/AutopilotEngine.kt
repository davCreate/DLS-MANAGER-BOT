package com.dlsautopilot.engine

import android.graphics.Bitmap
import android.util.Log
import com.dlsautopilot.DlsAutopilotApp
import com.dlsautopilot.capture.Frame
import com.dlsautopilot.core.calibration.CalibrationProfile
import com.dlsautopilot.core.calibration.DirectionEstimator
import com.dlsautopilot.core.image.RgbImage
import com.dlsautopilot.core.learning.AdaptiveLearner
import com.dlsautopilot.core.learning.EvaluatedDecision
import com.dlsautopilot.core.learning.OutcomeEvaluator
import com.dlsautopilot.core.learning.PerformanceMetrics
import com.dlsautopilot.core.model.GameObservation
import com.dlsautopilot.core.model.MinimapObservation
import com.dlsautopilot.core.model.Possession
import com.dlsautopilot.core.model.Vec2
import com.dlsautopilot.core.pipeline.PerceptionPipeline
import com.dlsautopilot.core.policy.AgentAction
import com.dlsautopilot.core.policy.BaselinePolicy
import com.dlsautopilot.core.policy.ButtonMapping
import com.dlsautopilot.core.policy.PhysicalButton
import com.dlsautopilot.core.policy.TacticalMode
import com.dlsautopilot.core.state.GameState
import com.dlsautopilot.core.state.GameStateMachine
import com.dlsautopilot.core.state.StateSnapshot
import com.dlsautopilot.core.vision.PossessionClassifier
import com.dlsautopilot.data.AppJson
import com.dlsautopilot.data.EventEntity
import com.dlsautopilot.data.MatchSessionEntity
import com.dlsautopilot.data.toEntity
import com.dlsautopilot.data.toEvaluated
import com.dlsautopilot.input.AutopilotAccessibilityService
import com.dlsautopilot.vision.OcrEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

enum class AgentState { STOPPED, RUNNING, PAUSED, EMERGENCY_STOPPED }

/** Everything the overlay shows. Every value comes from the live pipeline; null = not known. */
data class EngineStatus(
    val agent: AgentState = AgentState.STOPPED,
    val captureActive: Boolean = false,
    val accessibilityConnected: Boolean = false,
    val calibrationOk: Boolean = false,
    val game: StateSnapshot? = null,
    val mode: TacticalMode? = null,
    val possession: Possession? = null,
    val possessionConfidence: Float = 0f,
    val detectionConfidence: Float = 0f,
    val scoreOurs: Int? = null,
    val scoreTheirs: Int? = null,
    val captureFps: Float = 0f,
    val processingFps: Float = 0f,
    val processingMs: Long = 0,
    val currentAction: String = "none",
    val directionDeg: Float = 0f,
    val directionConfident: Boolean = false,
    val sessionId: Long? = null,
    val sessionDecisions: Int = 0,
    val note: String = "",
)

/** Snapshot for the debug panel (copied, small images only). */
data class DebugSnapshot(
    val ts: Long,
    val frameThumb: Bitmap?,
    val thumbScale: Float,
    val frameW: Int,
    val frameH: Int,
    val minimapImage: Bitmap,
    val minimap: MinimapObservation,
    val observation: GameObservation,
    val action: AgentAction?,
    val joystickVector: Vec2?,
    val possessionScores: Pair<Float, Float>,
    val ocrText: String,
    val calibration: CalibrationProfile,
)

/**
 * The real-time loop. Frames arrive on the capture thread and are handed over latest-frame-wins
 * (an AtomicReference plus a CONFLATED wake-up channel; an unconsumed older frame is recycled).
 * All processing happens on one dedicated worker thread:
 *   perception -> game state machine -> (RUNNING and PLAYING with enough confidence) policy -> gestures.
 * Experience is evaluated a short window after each decision and written to Room in batches.
 */
class AutopilotEngine(private val app: DlsAutopilotApp) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "dls-engine").apply { priority = Thread.NORM_PRIORITY + 1 } }
    private val dispatcher = worker.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val latestFrame = AtomicReference<Frame?>(null)
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private val pipeline = PerceptionPipeline(PossessionClassifier.fromResource())
    private val stateMachine = GameStateMachine()
    private val policy = BaselinePolicy()
    private val mapping = ButtonMapping()
    private val evaluator = OutcomeEvaluator()
    private val direction = DirectionEstimator()
    private val learner = AdaptiveLearner()
    val ocr = OcrEngine()

    private val _status = MutableStateFlow(EngineStatus())
    val status: StateFlow<EngineStatus> = _status
    private val _debug = MutableStateFlow<DebugSnapshot?>(null)
    val debug: StateFlow<DebugSnapshot?> = _debug

    /** Set by the debug screen / wizard so snapshots are produced even with debug mode off. */
    @Volatile var debugViewers = 0

    // Worker-thread state.
    private var calibration: CalibrationProfile? = null
    private var calibrationScreen = 0 to 0
    private var lastDecisionAt = 0L
    private var lastAction: AgentAction? = null
    private var lastJoystick: Vec2? = null
    private var prevBallForDirection: Vec2? = null
    private var lastOcrAt = 0L
    private var lastDebugAt = 0L
    private var lastScreenshotAt = 0L
    private var pendingWrites = ArrayList<EvaluatedDecision>()
    private var lastFlushAt = 0L
    private var inputsActive = false
    private var sessionId: Long? = null
    private var sessionPolicyId = 0L
    private var framesProcessed = 0
    private var framesBallValid = 0
    private var framesPlaying = 0
    private var sessionDecisions = 0
    private var lastScore: Pair<Int, Int>? = null
    private var fpsWindowStart = 0L
    private var fpsProcessed = 0
    private var fpsCapturedRef = 0L
    @Volatile private var capturedCounter: () -> Long = { 0L }

    init {
        scope.launch { loop() }
    }

    // ---------------------------------------------------------------- capture side (any thread)

    fun onFrame(frame: Frame) {
        latestFrame.getAndSet(frame)?.recycle()
        wake.trySend(Unit)
    }

    fun onCaptureStarted(counter: () -> Long) {
        capturedCounter = counter
        scope.launch {
            pipeline.reset(); stateMachine.reset(); ocr.clear()
            _status.value = _status.value.copy(captureActive = true, note = "capture running")
            event("capture", "screen capture started")
        }
    }

    fun onCaptureStopped(reason: String) {
        releaseInputs("capture stopped")
        scope.launch {
            latestFrame.getAndSet(null)?.recycle()
            val snap = stateMachine.onCaptureError(System.currentTimeMillis(), reason)
            val agent = if (_status.value.agent == AgentState.RUNNING) AgentState.PAUSED else _status.value.agent
            _status.value = _status.value.copy(captureActive = false, game = snap, agent = agent, captureFps = 0f, processingFps = 0f,
                currentAction = "none", note = "$reason. Press START to grant capture again.")
            event("capture", reason)
        }
    }

    // ---------------------------------------------------------------- controls (any thread)

    /** Explicit user START. Returns a reason when the agent cannot start. */
    fun start(): String? {
        val acc = AutopilotAccessibilityService.instance.value ?: return "Accessibility service is not enabled"
        if (!_status.value.captureActive) return "Screen capture is not running"
        val cal = loadCalibration() ?: return "Calibrate the joystick and buttons first"
        acc.gestures.arm()
        scope.launch {
            // Never leave an earlier session open (e.g. START pressed while PAUSED).
            if (sessionId != null) endSession("restarted")
            calibration = cal
            policy.reset(); evaluator.reset()
            val active = app.policies.active()
            policy.params = app.policies.paramsOf(active)
            sessionPolicyId = active.id
            framesProcessed = 0; framesBallValid = 0; framesPlaying = 0; sessionDecisions = 0; lastScore = null
            sessionId = app.db.sessions().insert(MatchSessionEntity(startedAt = System.currentTimeMillis(), policyVersionId = active.id))
            _status.value = _status.value.copy(agent = AgentState.RUNNING, sessionId = sessionId, sessionDecisions = 0,
                note = "running policy ${active.version}")
            event("agent", "START (policy ${active.version})")
        }
        return null
    }

    fun pause() {
        releaseInputs("pause", halt = true)
        scope.launch {
            if (_status.value.agent != AgentState.RUNNING) return@launch
            _status.value = _status.value.copy(agent = AgentState.PAUSED, currentAction = "none", note = "paused by user")
            event("agent", "PAUSE")
        }
    }

    fun resume(): String? {
        val acc = AutopilotAccessibilityService.instance.value ?: return "Accessibility service is not enabled"
        if (!_status.value.captureActive) return "Screen capture is not running"
        if (_status.value.agent != AgentState.PAUSED) return null
        acc.gestures.arm()
        scope.launch {
            _status.value = _status.value.copy(agent = AgentState.RUNNING, note = "resumed")
            event("agent", "RESUME")
        }
        return null
    }

    /** Releases inputs synchronously first, then ends the session. */
    fun emergencyStop() {
        releaseInputs("EMERGENCY STOP", halt = true)
        scope.launch {
            _status.value = _status.value.copy(agent = AgentState.EMERGENCY_STOPPED, currentAction = "none", note = "emergency stop")
            event("agent", "EMERGENCY STOP")
            endSession("emergency stop")
        }
    }

    fun stop(reason: String = "stopped") {
        releaseInputs(reason, halt = true)
        scope.launch {
            if (_status.value.agent != AgentState.STOPPED) event("agent", "STOP: $reason")
            _status.value = _status.value.copy(agent = AgentState.STOPPED, currentAction = "none", note = reason)
            endSession(reason)
        }
    }

    fun reloadCalibration() {
        scope.launch { calibration = loadCalibration() }
    }

    fun reloadPolicy() {
        scope.launch { policy.params = app.policies.activeParams() }
    }

    private fun releaseInputs(reason: String, halt: Boolean = false) {
        val acc = AutopilotAccessibilityService.instance.value ?: return
        if (halt) acc.gestures.releaseAll(reason) else acc.gestures.idle(reason)
        inputsActive = false
    }

    private fun loadCalibration(): CalibrationProfile? {
        val name = app.settings.settings.value.activeCalibration
        if (name.isEmpty()) return null
        return app.calibrations.load(name)?.takeIf { it.userConfirmed && it.validate().isEmpty() }
    }

    // ---------------------------------------------------------------- worker loop

    private suspend fun loop() {
        for (signal in wake) {
            val frame = latestFrame.getAndSet(null) ?: continue
            try {
                process(frame)
            } catch (t: Throwable) {
                Log.e(TAG, "frame processing failed", t)
                releaseInputs("processing error")
                _status.value = _status.value.copy(note = "processing error: ${t.javaClass.simpleName}")
            } finally {
                frame.recycle()
            }
        }
    }

    private fun process(frame: Frame) {
        val s = app.settings.settings.value
        val now = frame.timestampMs
        val cal = calibration ?: loadCalibration().also { calibration = it }
        val calForVision = cal ?: CalibrationProfile.defaultFor(frame.screenW, frame.screenH)
        val acc = AutopilotAccessibilityService.instance.value
        val fgPkg = if (acc == null) null else AutopilotAccessibilityService.foreground.value
        val gameForeground: Boolean? = fgPkg?.let { it in s.packages() }

        val res = pipeline.process(frame.image, now, calForVision, ocr.latest, gameForeground)
        if (now - lastOcrAt >= 500) {
            lastOcrAt = now
            ocr.submit(frame.image, now, calForVision, s.ourScoreOnRight)
        }
        val snap = stateMachine.update(res.cues)
        val obs = res.observation

        // Statistics.
        framesProcessed++
        if (obs.ball.valid) framesBallValid++
        if (snap.state == GameState.PLAYING) framesPlaying++
        obs.score?.let { lastScore = it.ours to it.theirs }
        fpsProcessed++
        if (fpsWindowStart == 0L) { fpsWindowStart = now; fpsCapturedRef = capturedCounter() }
        var capFps = _status.value.captureFps
        var procFps = _status.value.processingFps
        if (now - fpsWindowStart >= 1000) {
            val dt = (now - fpsWindowStart) / 1000f
            val cap = capturedCounter()
            capFps = (cap - fpsCapturedRef) / dt
            procFps = fpsProcessed / dt
            fpsWindowStart = now; fpsProcessed = 0; fpsCapturedRef = cap
        }

        // Outcomes of earlier decisions.
        if (sessionId != null) {
            pendingWrites.addAll(evaluator.onObservation(obs))
            if (now - lastFlushAt > 2000 && pendingWrites.isNotEmpty()) flushDecisions()
        }

        // Decide and act.
        var actionText = _status.value.currentAction
        val running = _status.value.agent == AgentState.RUNNING
        if (running && acc != null && cal != null && snap.allowsGameplay(s.confidenceThreshold)) {
            val intervalMs = (1000f / s.decisionHz).toLong()
            if (now - lastDecisionAt >= intervalMs) {
                // Learn the joystick -> pitch rotation from our own dribbling.
                val lj = lastJoystick
                val pb = prevBallForDirection
                if (lj != null && pb != null && obs.ball.valid && obs.possession.possession == Possession.OURS) {
                    direction.addSample(lj, obs.ball.position - pb)
                }
                prevBallForDirection = if (obs.ball.valid) obs.ball.position else null

                lastDecisionAt = now
                val action = policy.decide(obs, s.tuning())
                lastAction = action
                evaluator.onDecision(action, obs)
                sessionDecisions++
                actionText = execute(action, cal, frame.screenW, frame.screenH)
            }
        } else if (inputsActive) {
            releaseInputs(if (!running) "agent not running" else "game not confidently PLAYING (${snap.state})")
            lastJoystick = null
            prevBallForDirection = null
            actionText = "released: ${snap.state}"
        } else if (running && cal == null) {
            actionText = "no confirmed calibration"
        }

        val score = obs.score
        _status.value = _status.value.copy(
            accessibilityConnected = acc != null,
            calibrationOk = cal != null,
            game = snap,
            mode = if (running) lastAction?.mode else null,
            possession = obs.possession.possession,
            possessionConfidence = obs.possession.confidence,
            detectionConfidence = obs.detectionConfidence,
            scoreOurs = score?.ours, scoreTheirs = score?.theirs,
            captureFps = capFps, processingFps = procFps, processingMs = res.processingMs,
            currentAction = actionText,
            directionDeg = direction.angleDeg(), directionConfident = direction.confident,
            sessionDecisions = sessionDecisions,
        )

        // Debug snapshot (~3 Hz) and optional low-resolution screenshots (1 Hz, capped count).
        if ((s.debugMode || debugViewers > 0) && now - lastDebugAt > 330) {
            lastDebugAt = now
            _debug.value = debugSnapshot(frame, res.minimapImage, res.minimap, obs, res.possessionRaw.scoreHold to res.possessionRaw.scoreLost, calForVision)
        }
        if (s.recordDebugScreenshots && now - lastScreenshotAt > 1000) {
            lastScreenshotAt = now
            saveScreenshot(frame.image, now)
        }
    }

    private fun execute(action: AgentAction, cal: CalibrationProfile, sw: Int, sh: Int): String {
        val g = AutopilotAccessibilityService.instance.value?.gestures ?: return "no accessibility"
        val c = cal.joystickCenter.toPx(sw, sh)
        val joy = direction.pitchToJoystick(action.move)
        if (joy.length() > 0.05f) {
            val p = cal.joystickPoint(joy, sw, sh)
            g.setJoystick(c.x to c.y, p.x to p.y, action.durationMs.toLong() + 150)
            lastJoystick = joy
        } else {
            g.setJoystick(c.x to c.y, null, 0)
            lastJoystick = null
        }
        val phys = mapping.map(action.button)
        if (phys != PhysicalButton.NONE) {
            val pt = (if (phys == PhysicalButton.A) cal.buttonA else cal.buttonB).toPx(sw, sh)
            g.pressButton(phys.name, pt.x, pt.y, action.buttonHoldMs.toLong().coerceAtLeast(40))
        }
        inputsActive = true
        val btn = if (phys == PhysicalButton.NONE) "" else " + ${action.button}(${phys.name}) ${action.buttonHoldMs}ms"
        return "${action.mode} move(%.2f,%.2f)$btn".format(action.move.x, action.move.y)
    }

    // ---------------------------------------------------------------- persistence / learning

    private fun flushDecisions() {
        val sid = sessionId ?: return
        if (pendingWrites.isEmpty()) return
        val batch = pendingWrites
        pendingWrites = ArrayList()
        lastFlushAt = System.currentTimeMillis()
        try {
            app.db.decisions().insertAll(batch.map { it.toEntity(sid, sessionPolicyId, null) })
        } catch (t: Throwable) {
            Log.e(TAG, "decision write failed", t)
        }
    }

    private fun endSession(reason: String) {
        val sid = sessionId ?: return
        pendingWrites.addAll(evaluator.flush())
        flushDecisions()
        sessionId = null
        try {
            val decisions = app.db.decisions().forSession(sid).map { it.toEvaluated() }
            val metrics = PerformanceMetrics.compute(decisions, framesProcessed, framesBallValid)
            val metricsJson = AppJson.encodeToString(metrics)
            val row = app.db.sessions().get(sid)
            if (row != null) {
                app.db.sessions().update(row.copy(endedAt = System.currentTimeMillis(), framesProcessed = framesProcessed,
                    framesBallValid = framesBallValid, framesPlaying = framesPlaying, decisions = decisions.size,
                    lastScoreOurs = lastScore?.first, lastScoreTheirs = lastScore?.second, endReason = reason, metricsJson = metricsJson))
            }
            event("session", "session $sid ended ($reason): ${decisions.size} decisions, $framesPlaying PLAYING frames")
            adapt(sid, metricsJson)
        } catch (t: Throwable) {
            Log.e(TAG, "ending session failed", t)
            event("error", "ending session failed: ${t.message}")
        }
        _status.value = _status.value.copy(sessionId = null)
    }

    /** Bounded, interpretable parameter adaptation over recent local experience. Never trains a network. */
    private fun adapt(sid: Long, metricsJson: String) {
        val experience = app.db.decisions().latest(600).map { it.toEvaluated() }
        val active = app.policies.active()
        val update = learner.update(app.policies.paramsOf(active), experience)
        if (update.changes.isEmpty()) {
            event("learning", "no parameter change: ${update.note} (${update.samplesUsed} samples)")
            return
        }
        val auto = app.settings.settings.value.autoApplyAdaptiveUpdates
        val id = app.policies.appendAdaptive(active, update, listOf(sid), metricsJson, activate = auto)
        if (auto) policy.params = update.params
        event("learning", "new adaptive version id=$id (${update.changes.size} changes, ${if (auto) "activated" else "not activated"})")
    }

    private fun event(type: String, message: String) {
        try {
            app.db.events().insert(EventEntity(ts = System.currentTimeMillis(), sessionId = sessionId, type = type, message = message))
        } catch (t: Throwable) {
            Log.w(TAG, "event write failed", t)
        }
    }

    // ---------------------------------------------------------------- debug helpers

    private fun debugSnapshot(frame: Frame, mm: RgbImage, minimap: MinimapObservation, obs: GameObservation, ps: Pair<Float, Float>, cal: CalibrationProfile): DebugSnapshot {
        val img = frame.image
        val scale = minOf(1f, 480f / img.width)
        val tw = (img.width * scale).toInt().coerceAtLeast(1)
        val th = (img.height * scale).toInt().coerceAtLeast(1)
        val thumb = img.resampleRect(0f, 0f, img.width.toFloat(), img.height.toFloat(), tw, th)
        return DebugSnapshot(
            ts = frame.timestampMs,
            frameThumb = Bitmap.createBitmap(thumb.pixels, tw, th, Bitmap.Config.ARGB_8888),
            thumbScale = scale, frameW = img.width, frameH = img.height,
            minimapImage = Bitmap.createBitmap(mm.pixels, mm.width, mm.height, Bitmap.Config.ARGB_8888),
            minimap = minimap, observation = obs, action = lastAction, joystickVector = lastJoystick,
            possessionScores = ps, ocrText = ocr.lastText, calibration = cal,
        )
    }

    private fun saveScreenshot(img: RgbImage, ts: Long) {
        try {
            val dir = File(app.filesDir, "debug_frames").apply { mkdirs() }
            val files = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
            if (files.size >= 300) files.take(files.size - 299).forEach { it.delete() }
            val scale = minOf(1f, 640f / img.width)
            val w = (img.width * scale).toInt(); val h = (img.height * scale).toInt()
            val small = img.resampleRect(0f, 0f, img.width.toFloat(), img.height.toFloat(), w, h)
            val bmp = Bitmap.createBitmap(small.pixels, w, h, Bitmap.Config.ARGB_8888)
            FileOutputStream(File(dir, "frame_$ts.jpg")).use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            bmp.recycle()
        } catch (t: Throwable) {
            Log.w(TAG, "screenshot failed", t)
        }
    }

    companion object {
        private const val TAG = "AutopilotEngine"
    }
}
