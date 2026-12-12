package eu.kanade.tachiyomi.util

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import dev.zacsweers.metro.Inject
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.crash.PersistentCrashLogStore
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.BoundedLogcatCollector
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.CrashLogReportComposer
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.DiagnosticArchiveIntegrity
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.DiagnosticCaptureState
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.DiagnosticCaptureWindow
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.DiagnosticCrashContextStore
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.DiagnosticRecorderHealth
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.DiagnosticRuntimeSnapshot
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.LocalStructuredDiagnosticHistory
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.LogcatCapture
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.LogcatFailure
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.MangaAllSmokeReport
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.MangaAllSmokeStore
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.MangaAllTraceSummary
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.collectForExport
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.writeDiagnosticArchive
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.WebViewUtil
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import tachiyomi.core.common.util.lang.withNonCancellableContext
import tachiyomi.core.common.util.lang.withUIContext
import java.io.File
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import kotlin.time.Clock
import kotlin.time.TimeSource

@Inject
class CrashLogUtil(
    private val context: Context,
    private val extensionManager: ExtensionManager,
    private val preferences: BasePreferences,
    private val networkPreferences: NetworkPreferences,
    private val structuredHistory: LocalStructuredDiagnosticHistory,
    private val diagnosticRecorderHealth: DiagnosticRecorderHealth,
    private val diagnosticCaptureState: DiagnosticCaptureState,
    private val diagnosticCrashContextStore: DiagnosticCrashContextStore,
    private val diagnosticRuntimeSnapshot: DiagnosticRuntimeSnapshot,
    private val logcatCollector: BoundedLogcatCollector,
    private val smokeStore: MangaAllSmokeStore,
) {

    private val persistentCrashLogStore = PersistentCrashLogStore(context)

    suspend fun dumpLogs(exception: Throwable? = null) = withNonCancellableContext {
        try {
            val window = diagnosticCaptureState.latestWindow()
            val destination = File(context.externalCacheDir ?: context.cacheDir, "tsuzuki_logs.zip")
            val reportFile = createArchive(destination, window, exception = exception)
            shareArchive(reportFile)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            withUIContext { context.toast("Failed to get logs") }
        }
    }

    /** Build an archive without opening Android's share sheet. A null window is full history. */
    suspend fun createArchive(
        destination: File,
        window: DiagnosticCaptureWindow?,
        exception: Throwable? = null,
        testReport: String? = null,
    ): File = withContext(Dispatchers.IO) {
        fun checkSmokeAuthorization() {
            check(testReport == null || smokeStore.allowed()) { "Smoke export persistence revoked" }
        }
        checkSmokeAuthorization()
        val exportStarted = TimeSource.Monotonic.markNow()
        val phaseMillis = linkedMapOf<String, Long>()
        val smokeReport = testReport?.let {
            Json { ignoreUnknownKeys = true }.decodeFromString(MangaAllSmokeReport.serializer(), it)
        }
        val debugInfo = getDebugInfo()
        val extensionsInfo = getExtensionsInfo()
        val exceptionText = exception?.stackTraceToString()
        val captureWindow = window?.let {
            "capture_id=${it.id.take(8)} start_ms=${it.startedAtMillis} end_ms=${it.endedAtMillis}"
        }
        val verboseLogging = networkPreferences.verboseLogging.get()
        val runtimeSnapshot = buildString {
            appendLine(diagnosticRuntimeSnapshot.build())
            appendLine("verbose_logging=$verboseLogging")
            appendLine("incognito=${preferences.incognitoMode.get()}")
            appendLine("installed_extensions=${extensionManager.getInstalledExtensions().size}")
            appendLine("detailed_capture_active=${diagnosticCaptureState.isDetailedCaptureActive()}")
            appendLine("Historical process exits (Android):")
            append(processExitHistory())
        }
        val crashContext = diagnosticCrashContextStore.describe()
        val persistentCrash = persistentCrashLogStore.read()
        phaseMillis["prepare"] = exportStarted.elapsedNow().inWholeMilliseconds
        val logcatStarted = TimeSource.Monotonic.markNow()
        val logcat = try {
            logcatCollector.collectForExport(verboseLogging)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            LogcatCapture.unavailable(LogcatFailure.START_FAILED)
        }
        phaseMillis["logcat"] = logcatStarted.elapsedNow().inWholeMilliseconds
        checkSmokeAuthorization()
        writeDiagnosticArchive(destination, beforePublish = ::checkSmokeAuthorization) { zip ->
            val summaries = linkedMapOf<String, String>()
            // Include the same bounded projection for a manual detailed capture so a real Reader
            // presentation can be inspected without pretending the automated runner rendered it.
            val traceSummary = if (testReport != null || window != null) MangaAllTraceSummary() else null
            for ((name, catalog) in listOf("runtime.jsonl" to false, "catalog.jsonl" to true)) {
                checkSmokeAuthorization()
                val laneStarted = TimeSource.Monotonic.markNow()
                zip.putNextEntry(ZipEntry(name))
                val writer = OutputStreamWriter(zip, Charsets.UTF_8).buffered()
                val result = if (testReport != null && window == null) {
                    "export_complete=false reason=test_capture_window_unavailable"
                } else {
                    val output = if (!catalog && traceSummary != null) traceSummary.observe(writer) else writer
                    structuredHistory.exportLane(catalog, output, window)
                }
                writer.flush()
                zip.closeEntry()
                summaries[name] = result
                phaseMillis[name] = laneStarted.elapsedNow().inWholeMilliseconds
            }
            val health = diagnosticRecorderHealth.snapshot()
            val report = CrashLogReportComposer.compose(
                debugInfo = debugInfo,
                extensionsInfo = extensionsInfo,
                exception = exceptionText,
                diagnosticSummary = summaries.entries.joinToString("\n") { (name, result) -> "$name $result" } +
                    "\nWriter health: $health" +
                    "\nCounts refer to retained records; cap rotation can evict earlier history. " +
                    "Compare first/last timestamps with capture window.",
                structuredHistory = "See runtime.jsonl and catalog.jsonl in this archive.",
                logcat = logcat,
                runtimeSnapshot = runtimeSnapshot,
                captureWindow = captureWindow,
                crashContext = crashContext,
                persistentCrash = persistentCrash,
            )
            if (traceSummary != null) {
                checkSmokeAuthorization()
                val traceStarted = TimeSource.Monotonic.markNow()
                zip.putNextEntry(ZipEntry("mangaall-trace-summary.json"))
                val writer = OutputStreamWriter(zip, Charsets.UTF_8).buffered()
                traceSummary.writeTo(writer, summaries.getValue("runtime.jsonl"), smokeReport)
                writer.flush()
                zip.closeEntry()
                phaseMillis["trace_summary"] = traceStarted.elapsedNow().inWholeMilliseconds
            }
            if (testReport != null) {
                checkSmokeAuthorization()
                zip.putNextEntry(ZipEntry("smoke-report.json"))
                zip.write(testReport.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("report.txt"))
            zip.write(report.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            phaseMillis["before_manifest"] = exportStarted.elapsedNow().inWholeMilliseconds
            val integrity = DiagnosticArchiveIntegrity(
                schemaVersion = if (traceSummary != null) 2 else 1,
                runId = smokeReport?.runId,
                captureId = window?.id,
                startMillis = window?.startedAtMillis,
                endMillis = window?.endedAtMillis,
                lanes = summaries,
                logcatFailures = logcat.failures.map { it.marker },
                traceSummaryComplete = traceSummary?.projectionComplete,
                exportPhaseMillis = phaseMillis,
            )
            zip.putNextEntry(ZipEntry("archive-integrity.json"))
            val manifest = Json.encodeToString(DiagnosticArchiveIntegrity.serializer(), integrity)
            zip.write(manifest.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }

    /** Sharing is an explicit user action, independent of archive creation. */
    fun shareArchive(reportFile: File) {
        val uri = reportFile.getUriCompat(context)
        context.startActivity(uri.toShareIntent(context, "application/zip"))
    }

    suspend fun clearLogs(): Boolean = withContext(Dispatchers.IO) {
        diagnosticCaptureState.clear()
        diagnosticCrashContextStore.clear()
        diagnosticRecorderHealth.reset()
        val historyCleared = structuredHistory.clear()
        val crashCleared = persistentCrashLogStore.clear()
        val smokeCleared = smokeStore.clear()
        var cachedReportsCleared = true
        listOfNotNull(
            context.externalCacheDir?.let { File(it, "tsuzuki_logs.txt") },
            context.externalCacheDir?.let { File(it, "tsuzuki_logs.zip") },
            context.externalCacheDir?.let { File(it, "mihon_crash_logs.txt") },
            File(context.cacheDir, "tsuzuki_startup_crash.txt"),
            File(context.cacheDir, "tsuzuki_logs.zip"),
        ).forEach { file ->
            if (file.exists() && !file.delete()) cachedReportsCleared = false
        }
        historyCleared && crashCleared && cachedReportsCleared && smokeCleared
    }

    // Native crashes, LMK kills and ANRs may never run the JVM uncaught
    // handler. Android's own history survives a process restart.
    private fun processExitHistory(): String {
        if (Build.VERSION.SDK_INT < 30) return "unavailable"
        return runCatching {
            val manager = context.getSystemService(ActivityManager::class.java)
                ?: return@runCatching "unavailable"
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 12)
                .filter {
                    it.processName == context.packageName || it.processName.startsWith(context.packageName + ":")
                }
                .joinToString("\n") { info ->
                    "  process=${info.processName} timestamp_ms=${info.timestamp} reason=${info.reason} " +
                        "status=${info.status} importance=${info.importance} pss_kib=${info.pss} rss_kib=${info.rss}" +
                        " description=${info.description?.take(512).orEmpty().replace('\n', ' ')}"
                }.ifBlank { "(none)" }
        }.getOrDefault("unavailable")
    }

    fun getDebugInfo(): String {
        val now = Clock.System.now()
        val tz = TimeZone.currentSystemDefault()
        val versionInfo = "${BuildConfig.VERSION_NAME} " +
            "(${BuildConfig.COMMIT_SHA}, ${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TIME})"
        return """
            App ID: ${BuildConfig.APPLICATION_ID}
            App version: $versionInfo
            Installation ID: ${preferences.installationId.get()}
            Android version: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}; build ${Build.DISPLAY})
            Device brand: ${Build.BRAND}
            Device manufacturer: ${Build.MANUFACTURER}
            Device name: ${Build.DEVICE} (${Build.PRODUCT})
            Device model: ${Build.MODEL}
            WebView: ${WebViewUtil.getVersion(context)}
            Current time: ${now.toLocalDateTime(tz)}${tz.offsetAt(now)}
        """.trimIndent()
    }

    private suspend fun getExtensionsInfo(): String? {
        val availableExtensions = extensionManager.availableExtensionsFlow.value.associateBy { it.pkgName }

        val extensionInfoList = extensionManager.getInstalledExtensions()
            .sortedBy { it.name }
            .mapNotNull {
                val availableExtension = availableExtensions[it.pkgName]
                val hasUpdate = (availableExtension?.versionCode ?: 0) > it.versionCode

                if (!hasUpdate && !it.isObsolete) return@mapNotNull null

                """
                    - ${it.name}
                      Installed: ${it.versionName} / Available: ${availableExtension?.versionName ?: "?"}
                      Orphaned: ${it.isObsolete}
                """.trimIndent()
            }

        return if (extensionInfoList.isNotEmpty()) {
            (listOf("Problematic extensions:") + extensionInfoList)
                .joinToString("\n")
        } else {
            null
        }
    }
}
