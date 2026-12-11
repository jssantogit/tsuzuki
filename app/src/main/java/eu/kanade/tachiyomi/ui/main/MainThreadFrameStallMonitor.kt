package eu.kanade.tachiyomi.ui.main

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Detects large main-looper frame gaps, not the root cause of an ANR.
 * A missed frame can be caused by UI work, process scheduling or GC; correlate
 * this timestamp with the separately timed chapter reconciliation/UI phases.
 * This does not claim that a frame gap alone proves the blocking function.
 */
internal class MainThreadFrameGapDetector(
    private val thresholdMs: Long = 200L,
    private val maxReports: Int = 64,
) {
    private var lastFrameNanos: Long? = null
    private var reports = 0

    init {
        require(thresholdMs >= 1)
        require(maxReports >= 1)
    }

    fun reset() {
        lastFrameNanos = null
        reports = 0
    }

    fun observe(frameTimeNanos: Long, capturing: Boolean): Long? {
        if (!capturing) {
            reset()
            return null
        }
        val previous = lastFrameNanos
        lastFrameNanos = frameTimeNanos
        if (previous == null || frameTimeNanos <= previous) return null
        val gapMs = (frameTimeNanos - previous) / 1_000_000L
        if (gapMs < thresholdMs || reports >= maxReports) return null
        reports++
        return gapMs
    }
}

/**
 * Detects one outstanding main-looper heartbeat delay while it is still happening.
 * A background observer owns this detector; it never reads application content.
 */
internal class MainThreadHeartbeatGapDetector(
    private val thresholdMs: Long = 2_000L,
    private val maxReports: Int = 16,
) {
    private var reportedPulse: Long? = null
    private var reports = 0

    init {
        require(thresholdMs > 0 && maxReports > 0)
    }

    fun observe(lastPulseMs: Long, nowMs: Long): Long? {
        val elapsed = nowMs - lastPulseMs
        if (elapsed < thresholdMs || reports >= maxReports || reportedPulse == lastPulseMs) return null
        reportedPulse = lastPulseMs
        reports++
        return elapsed
    }
}

/**
 * Starts and stops with the foreground Activity; never stores raw stack traces
 * or adds an uncapped per-frame diagnostic stream. Events are emitted only
 * inside a user-controlled detailed-capture window.
 * Full Android acceptance must verify this observer on a resumed Activity.
 */
internal class MainThreadFrameStallMonitor(
    private val recorder: StructuredDiagnosticRecorder,
    private val choreographer: Choreographer = Choreographer.getInstance(),
    private val subsystem: DiagnosticSubsystem = DiagnosticSubsystem.APP,
) : Choreographer.FrameCallback {
    private val detector = MainThreadFrameGapDetector()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var running = false
    private var observingFrames = false
    private val lastMainPulse = AtomicLong()
    private var heartbeatWorker: ScheduledExecutorService? = null
    private var heartbeatActive: AtomicBoolean? = null

    // Detailed capture is not a Flow. Poll cheaply while the Activity is resumed
    // rather than requesting every display frame for the application's lifetime.
    private val checkCapture = object : Runnable {
        override fun run() {
            if (!running) return
            lastMainPulse.set(SystemClock.uptimeMillis())
            val active = recorder.detailedCaptureActive
            if (active && !observingFrames) {
                observingFrames = true
                detector.reset()
                startHeartbeatWorker()
                choreographer.postFrameCallback(this@MainThreadFrameStallMonitor)
            } else if (!active && observingFrames) {
                observingFrames = false
                stopHeartbeatWorker()
                choreographer.removeFrameCallback(this@MainThreadFrameStallMonitor)
                detector.reset()
            }
            mainHandler.postDelayed(this, 250L)
        }
    }

    fun start() {
        if (running) return
        running = true
        detector.reset()
        checkCapture.run()
    }

    fun stop() {
        if (!running) return
        running = false
        mainHandler.removeCallbacks(checkCapture)
        stopHeartbeatWorker()
        if (observingFrames) choreographer.removeFrameCallback(this)
        observingFrames = false
        detector.reset()
    }

    private fun startHeartbeatWorker() {
        stopHeartbeatWorker()
        val heartbeatDetector = MainThreadHeartbeatGapDetector()
        val worker = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "tsuzuki-main-heartbeat").apply { isDaemon = true }
        }
        val active = AtomicBoolean(true)
        heartbeatActive = active
        heartbeatWorker = worker
        worker.scheduleWithFixedDelay(
            {
                runCatching {
                    if (active.get() && recorder.detailedCaptureActive) {
                        heartbeatDetector.observe(lastMainPulse.get(), SystemClock.uptimeMillis())?.let { gap ->
                            if (active.get()) recordStall(DiagnosticEventName.APP_MAIN_HEARTBEAT_STALL, gap)
                        }
                    }
                }
            },
            500L,
            500L,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun stopHeartbeatWorker() {
        heartbeatActive?.set(false)
        heartbeatActive = null
        heartbeatWorker?.shutdownNow()
        heartbeatWorker = null
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running || !observingFrames) return
        val capturing = recorder.detailedCaptureActive
        detector.observe(frameTimeNanos, capturing)?.let { gapMillis ->
            recordStall(DiagnosticEventName.APP_FRAME_STALL, gapMillis)
        }
        choreographer.postFrameCallback(this)
    }

    private fun recordStall(name: DiagnosticEventName, gapMillis: Long) {
        runCatching {
            recorder.record(
                StructuredDiagnosticEvent(
                    timestampMillis = System.currentTimeMillis(),
                    severity = DiagnosticSeverity.WARN,
                    subsystem = subsystem,
                    name = name,
                    sessionId = recorder.sessionId,
                    operationId = null,
                    stage = DiagnosticStage.RENDER,
                    outcome = DiagnosticOutcome.PARTIAL,
                    durationMillis = gapMillis.coerceAtMost(86_400_000L),
                ),
            )
        }
    }
}
