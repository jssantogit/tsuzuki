package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.notificationBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import java.util.UUID

/** User-started, non-sticky data sync. The runner owns the durable report and cancellation export. */
class MangaAllSmokeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val runner by lazy { appGraph.mangaAllSmokeRunner }
    private var runJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var runToken: String? = null
    private var destroyed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            val token = intent.getStringExtra(EXTRA_TOKEN)
            if (token == null || token == runToken) runJob?.cancel()
            if (runJob == null) stopSelf()
            return START_NOT_STICKY
        }
        if (runJob?.isCompleted == false) return START_NOT_STICKY
        val input = intent?.getStringExtra(EXTRA_CORPUS)
        if (intent?.action != ACTION_START || input == null || !runner.launchPending.value) {
            stopSelf()
            return START_NOT_STICKY
        }
        runToken = UUID.randomUUID().toString()
        try {
            ServiceCompat.startForeground(
                this,
                Notifications.ID_MANGAALL_SMOKE,
                buildNotification(SmokeRunnerState(), ongoing = true).build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
            acquireWakeLock()
        } catch (error: Exception) {
            releaseWakeLock()
            runner.releaseLaunch(error.javaClass.simpleName)
            stopSelf()
            return START_NOT_STICKY
        }

        val checkPageLists = intent.getBooleanExtra(EXTRA_CHECK_PAGES, false)
        runJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var failure: String? = null
            val previousRunId = runner.state.value.report?.runId
            val progress = launch {
                runner.state.collect { state ->
                    if (state.running || state.exporting) {
                        publishNotification(Notifications.ID_MANGAALL_SMOKE, state, ongoing = true)
                    }
                }
            }
            try {
                runner.execute(input, checkPageLists)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failure = error.javaClass.simpleName
            } finally {
                progress.cancel()
                releaseWakeLock()
                if (!destroyed) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    val state = runner.state.value
                    val newReport = state.report?.runId != null && state.report.runId != previousRunId
                    if (failure != null || (newReport && (state.archiveReady || state.error != null))) {
                        val finalState = if (failure != null) {
                            SmokeRunnerState(error = failure)
                        } else {
                            state
                        }
                        publishNotification(Notifications.ID_MANGAALL_SMOKE_COMPLETE, finalState, ongoing = false)
                    }
                    stopSelf()
                }
                runner.releaseLaunch(failure)
            }
        }
        return START_NOT_STICKY
    }

    private fun acquireWakeLock() {
        val power = requireNotNull(getSystemService(PowerManager::class.java))
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:MangaAllSmoke").apply {
            setReferenceCounted(false)
            // Existing capture expires after two hours; allow a bounded export grace period.
            acquire(125L * 60 * 1_000)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun buildNotification(state: SmokeRunnerState, ongoing: Boolean): NotificationCompat.Builder {
        val report = state.report
        val completed = report?.works?.count { it.finished } ?: 0
        val total = report?.let { it.works.size + it.remainingTitles.size } ?: 0
        val passed = report?.works?.count { it.passed } ?: 0
        return notificationBuilder(Notifications.CHANNEL_MANGAALL_SMOKE) {
            setSmallIcon(R.drawable.ic_mihon)
            setContentTitle(stringResource(MR.strings.tsuzuki_smoke_title))
            setOnlyAlertOnce(true)
            setOngoing(ongoing)
            setAutoCancel(!ongoing)
            setShowWhen(false)
            setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            val message = when {
                state.exporting -> stringResource(MR.strings.tsuzuki_smoke_exporting)
                ongoing && total > 0 -> stringResource(MR.strings.tsuzuki_smoke_progress, completed, total, passed)
                ongoing -> stringResource(MR.strings.tsuzuki_smoke_stage_running)
                state.archiveReady && report?.outcome == SmokeOutcome.PASSED && report.captureComplete ->
                    stringResource(MR.strings.tsuzuki_smoke_completed)
                state.archiveReady -> stringResource(MR.strings.tsuzuki_smoke_partial)
                else -> stringResource(MR.strings.tsuzuki_smoke_failed)
            }
            setContentText(message)
            if (ongoing) {
                setProgress(total.coerceAtLeast(1), completed, total == 0 || state.exporting)
                val cancel = Intent(this@MangaAllSmokeService, MangaAllSmokeService::class.java)
                    .setAction(ACTION_CANCEL)
                    .setData(Uri.parse("tsuzuki://smoke/cancel/$runToken"))
                    .putExtra(EXTRA_TOKEN, runToken)
                val pending = PendingIntent.getService(
                    this@MangaAllSmokeService,
                    0,
                    cancel,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                if (!state.exporting) addAction(0, stringResource(MR.strings.action_cancel), pending)
            }
            packageManager.getLaunchIntentForPackage(packageName)?.let { intent ->
                setContentIntent(
                    PendingIntent.getActivity(
                        this@MangaAllSmokeService,
                        0,
                        intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun publishNotification(id: Int, state: SmokeRunnerState, ongoing: Boolean) {
        val manager = NotificationManagerCompat.from(this)
        if (manager.areNotificationsEnabled()) {
            runCatching { manager.notify(id, buildNotification(state, ongoing).build()) }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android requires a prompt stop after the platform foreground-service budget expires.
        runJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        destroyed = true
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_START = "tsuzuki.smoke.START"
        private const val ACTION_CANCEL = "tsuzuki.smoke.CANCEL"
        private const val EXTRA_CORPUS = "corpus"
        private const val EXTRA_CHECK_PAGES = "check_pages"
        private const val EXTRA_TOKEN = "run_token"

        fun start(context: Context, input: String, checkPageLists: Boolean): Boolean {
            val runner = context.appGraph.mangaAllSmokeRunner
            if (!runner.reserveLaunch()) return false
            return try {
                val intent = Intent(context, MangaAllSmokeService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_CORPUS, input)
                    .putExtra(EXTRA_CHECK_PAGES, checkPageLists)
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (error: Exception) {
                runner.releaseLaunch(error.javaClass.simpleName)
                false
            }
        }

        fun cancel(context: Context) {
            context.startService(Intent(context, MangaAllSmokeService::class.java).setAction(ACTION_CANCEL))
        }
    }
}
