package tachiyomi.data.tsuzuki.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.SanitizedStructuredDiagnosticEvent
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.charset.StandardCharsets
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

/** Queue admission is not confirmation of a completed file write. */
enum class DiagnosticHistorySubmission {
    QUEUED,
    DISABLED,
    CLOSED,
    QUEUE_FULL,
    WRITER_REJECTED,
}

/** Best-effort, bounded JSONL history. Only sanitized domain events are accepted. */
class StructuredDiagnosticHistory internal constructor(
    directory: File,
    private val persistenceEnabled: () -> Boolean,
    private val writerExecutor: ExecutorService,
    private val ownsWriterExecutor: Boolean,
    private val maxBytes: Long,
    private val maxAgeMillis: Long,
    private val clockMillis: () -> Long,
    private val lockTimeoutMillis: Long = LOCK_TIMEOUT_MILLIS,
    private val maxPendingEvents: Int = DEFAULT_QUEUE_CAPACITY,
) : AutoCloseable {

    constructor(
        directory: File,
        persistenceEnabled: () -> Boolean,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        catalogLane: Boolean = false,
    ) : this(
        directory = directory,
        persistenceEnabled = persistenceEnabled,
        writerExecutor = if (catalogLane) catalogExecutor else runtimeExecutor,
        ownsWriterExecutor = false,
        maxBytes = maxBytes,
        maxAgeMillis = DEFAULT_MAX_AGE_MILLIS,
        clockMillis = System::currentTimeMillis,
    )

    private val rootDirectory = directory
    private val rootLock = ROOT_LOCKS.computeIfAbsent(directory.absoluteFile.normalize().path) { ReentrantLock() }
    private val instanceDirectory = File(directory, "instance-${UUID.randomUUID()}")
    private val droppedEvents = AtomicReference(DroppedEvents())
    private val closed = AtomicLong(0)
    private val json = Json { explicitNulls = false }
    private val pendingLock = Any()
    private val pendingEvents = ArrayDeque<SanitizedStructuredDiagnosticEvent>()
    private var drainScheduled = false
    private var inFlightEvents = 0
    private var submissionRevision = 0L
    private var acceptedSubmissions = 0L
    private var rejectedSubmissions = 0L
    private val syncedEvents = AtomicLong()
    private val failedAppendEvents = AtomicLong()
    private val revokedEvents = AtomicLong()

    init {
        require(maxBytes > 0)
        require(maxAgeMillis > 0)
        require(maxPendingEvents > 0)
    }

    /** Enqueues a sanitized event. Queue saturation and storage errors never escape. */
    fun submit(event: SanitizedStructuredDiagnosticEvent) {
        submitWithReceipt(event)
    }

    fun submitWithReceipt(event: SanitizedStructuredDiagnosticEvent): DiagnosticHistorySubmission {
        if (!isEnabled()) return DiagnosticHistorySubmission.DISABLED
        return synchronized(pendingLock) {
            submissionRevision++
            if (closed.get() != 0L) {
                rememberDrops(DroppedEvents.from(listOf(event)))
                rejectedSubmissions++
                return@synchronized DiagnosticHistorySubmission.CLOSED
            }
            if (pendingEvents.size >= maxPendingEvents) {
                rememberDrops(DroppedEvents.from(listOf(event)))
                rejectedSubmissions++
                return@synchronized DiagnosticHistorySubmission.QUEUE_FULL
            }
            pendingEvents.addLast(event)
            if (!drainScheduled) {
                drainScheduled = true
                try {
                    writerExecutor.execute(::drainPendingEvents)
                } catch (_: RuntimeException) {
                    rememberDrops(DroppedEvents.from(pendingEvents))
                    pendingEvents.clear()
                    drainScheduled = false
                    rejectedSubmissions++
                    return@synchronized DiagnosticHistorySubmission.WRITER_REJECTED
                }
            }
            acceptedSubmissions++
            DiagnosticHistorySubmission.QUEUED
        }
    }

    private fun drainPendingEvents() {
        while (true) {
            val events = synchronized(pendingLock) {
                if (pendingEvents.isEmpty()) {
                    drainScheduled = false
                    return
                }
                List(minOf(pendingEvents.size, MAX_BATCH_EVENTS)) { pendingEvents.removeFirst() }.also {
                    inFlightEvents = it.size
                }
            }
            try {
                if (!isEnabled()) {
                    revokedEvents.addAndGet(events.size.toLong())
                    droppedEvents.set(DroppedEvents())
                    continue
                }
                // Small stores retain their existing per-record rotation semantics.
                if (maxBytes < SEGMENT_BYTES) {
                    events.forEach { writeEvents(listOf(it)) }
                } else {
                    writeEvents(events)
                }
            } finally {
                synchronized(pendingLock) { inFlightEvents = 0 }
            }
        }
    }

    private fun writeEvents(events: List<SanitizedStructuredDiagnosticEvent>) {
        val dropped = droppedEvents.getAndSet(DroppedEvents())
        try {
            val records = buildList {
                if (dropped.count > 0) add(encodeDroppedRecord(dropped, clockMillis().coerceAtLeast(0)))
                events.forEach { add(StructuredDiagnosticHistoryJson.serialize(it)) }
            }
            when (appendRecords(records)) {
                AppendResult.WRITTEN -> syncedEvents.addAndGet(events.size.toLong())
                AppendResult.DISABLED -> {
                    revokedEvents.addAndGet(events.size.toLong())
                    droppedEvents.set(DroppedEvents())
                }
                AppendResult.FAILED -> {
                    failedAppendEvents.addAndGet(events.size.toLong())
                    rememberDrops(dropped.merge(DroppedEvents.from(events)))
                }
            }
        } catch (_: RuntimeException) {
            failedAppendEvents.addAndGet(events.size.toLong())
            rememberDrops(dropped.merge(DroppedEvents.from(events)))
        }
    }

    /** Waits for accepted writes and records pending saturation when persistence remains enabled. */
    fun flush(timeoutMillis: Long = DEFAULT_FLUSH_TIMEOUT_MILLIS): Boolean {
        if (!isEnabled()) {
            droppedEvents.set(DroppedEvents())
            return true
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis.coerceAtLeast(0))
        val barrier: Future<Boolean> = try {
            submitFlushTask(deadline)
        } catch (_: RuntimeException) {
            return false
        } ?: return false
        return try {
            val remaining = (deadline - System.nanoTime()).coerceAtLeast(0)
            barrier.get(remaining, TimeUnit.NANOSECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Exception) {
            false
        }
    }

    /** Clears all persisted structured diagnostic segments owned by this store. */
    fun clear(timeoutMillis: Long = DEFAULT_FLUSH_TIMEOUT_MILLIS): Boolean {
        if (!flush(timeoutMillis)) return false
        return try {
            withRootLock {
                var removed = true
                segmentFiles().forEach { file ->
                    if (file.exists() && !file.delete()) removed = false
                }
                droppedEvents.set(DroppedEvents())
                pruneEmptyInstanceDirectories()
                removed
            }
        } catch (_: Exception) {
            false
        }
    }

    /** Returns a bounded snapshot after flushing, or an empty string when storage is unavailable. */
    fun snapshot(
        maxSnapshotBytes: Long = maxBytes,
        flushTimeoutMillis: Long = DEFAULT_FLUSH_TIMEOUT_MILLIS,
    ): String {
        flush(flushTimeoutMillis)
        if (!isEnabled()) return ""
        val limit = maxSnapshotBytes.coerceAtLeast(
            0,
        ).coerceAtMost(maxBytes).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (limit == 0) return ""
        return try {
            withRootLock {
                if (!isEnabled()) return@withRootLock ""
                pruneExpired(clockMillis().coerceAtLeast(0))
                if (!pruneToCap(null, 0)) return@withRootLock ""
                if (!isEnabled()) return@withRootLock ""
                val lines = segmentFiles().sortedBy { it.name }.flatMap { file ->
                    runCatching { file.readLines(StandardCharsets.UTF_8) }
                        .getOrDefault(emptyList())
                        .filter(::isValidRecord)
                }
                val output = ArrayDeque<String>()
                var bytes = 0
                for (line in lines.asReversed()) {
                    val lineBytes = line.toByteArray(StandardCharsets.UTF_8).size + 1
                    if (lineBytes > limit) continue
                    if (bytes + lineBytes > limit) break
                    output.addFirst(line)
                    bytes += lineBytes
                }
                if (output.isEmpty()) "" else output.joinToString(separator = "\n", postfix = "\n")
            }
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Stream a bounded retained history window without allocating a full report in RAM.
     * A partial read is explicitly marked; writer drops remain in the JSONL.
     */
    fun exportTo(output: Appendable, startMillis: Long?, endMillis: Long?): String {
        val flushed = flush()
        val initialActivity = writerActivity()
        var count = 0L
        var invalid = 0L
        var droppedMarkers = 0L
        var droppedReported = 0L
        var partialDropRanges = 0L
        var legacyDropMarkers = 0L
        var legacyDropsOutsideWindow = 0L
        var oldestRetained: Long? = null
        var newestRetained: Long? = null
        var retainedSegments = 0
        var first: Long? = null
        var last: Long? = null
        var retainedBytes = 0L
        var captureStartSeen = false
        var captureStopSeen = false
        var readFailure = "none"
        val complete = try {
            withRootLock {
                if (!isEnabled()) {
                    readFailure = "persistence_disabled"
                    return@withRootLock false
                }
                pruneExpired(clockMillis().coerceAtLeast(0))
                val files = segmentFiles().sortedBy { it.name }
                retainedBytes = files.sumOf(File::length)
                retainedSegments = files.size
                files.forEach { file ->
                    file.useLines(StandardCharsets.UTF_8) { lines ->
                        for (line in lines) {
                            if (!isEnabled()) {
                                readFailure = "persistence_disabled"
                                return@withRootLock false
                            }
                            val timestamp = EXPORT_TIMESTAMP.find(line)?.groupValues?.get(1)?.toLongOrNull()
                            if (timestamp == null || !isValidRecord(line)) {
                                invalid++
                                continue
                            }
                            oldestRetained = minOf(oldestRetained ?: timestamp, timestamp)
                            newestRetained = maxOf(newestRetained ?: timestamp, timestamp)
                            val isDrop = line.contains("\"recordType\":\"dropped_events\"")
                            val lossStart = if (isDrop) {
                                EXPORT_DROP_START.find(line)?.groupValues?.get(1)?.toLongOrNull()
                            } else {
                                null
                            }
                            val lossEnd = if (isDrop) {
                                EXPORT_DROP_END.find(line)?.groupValues?.get(1)?.toLongOrNull()
                            } else {
                                null
                            }
                            val hasLossRange = lossStart != null && lossEnd != null && lossStart <= lossEnd
                            val rangeStart = if (hasLossRange) requireNotNull(lossStart) else timestamp
                            val rangeEnd = if (hasLossRange) requireNotNull(lossEnd) else timestamp
                            if (isDrop && !hasLossRange && endMillis != null && timestamp > endMillis) {
                                legacyDropsOutsideWindow++
                            }
                            if ((startMillis != null && rangeEnd < startMillis) ||
                                (endMillis != null && rangeStart > endMillis)
                            ) {
                                continue
                            }
                            output.append(line).append('\n')
                            count++
                            if (isDrop) {
                                droppedMarkers++
                                if (!hasLossRange) {
                                    legacyDropMarkers++
                                } else if ((startMillis != null && rangeStart < startMillis) ||
                                    (endMillis != null && rangeEnd > endMillis)
                                ) {
                                    partialDropRanges++
                                }
                                val reported = EXPORT_DROP_COUNT.find(line)?.groupValues?.get(1)?.toLongOrNull()
                                if (reported == null) {
                                    invalid++
                                } else {
                                    droppedReported += minOf(reported, Long.MAX_VALUE - droppedReported)
                                }
                            }
                            if (line.contains("\"name\":\"capture_session_started\"")) captureStartSeen = true
                            if (line.contains("\"name\":\"capture_session_stopped\"")) captureStopSeen = true
                            first = minOf(first ?: timestamp, timestamp)
                            last = maxOf(last ?: timestamp, timestamp)
                        }
                    }
                }
                true
            }
        } catch (error: Exception) {
            // Export a class name only: filesystem exception messages can contain private paths.
            readFailure = error.javaClass.simpleName
            false
        }
        val unreportedDrops = droppedEvents.get().count
        val finalActivity = writerActivity()
        val queuedEvents = finalActivity.pending
        val concurrentSubmissions = initialActivity.revision != finalActivity.revision
        val writerBusy = initialActivity.inFlight > 0 || finalActivity.inFlight > 0 || initialActivity.pending > 0
        val lossDetected = invalid > 0 || droppedReported > 0 || unreportedDrops > 0
        val lossAttributionUncertain = partialDropRanges > 0 || legacyDropMarkers > 0 || legacyDropsOutsideWindow > 0
        // A sparse lane may legitimately have no early events; this is a
        // coverage warning rather than proof of eviction. Never claim capture
        // completeness just because the retained files were read successfully.
        val windowStartBeforeRetained = startMillis != null && oldestRetained?.let { it > startMillis } == true
        val exportComplete = complete && flushed && !lossDetected && queuedEvents == 0 &&
            !writerBusy && !concurrentSubmissions && !lossAttributionUncertain
        return "records=$count first_ms=$first last_ms=$last invalid_records=$invalid " +
            "retained_bytes=$retainedBytes cap_bytes=$maxBytes retained_segments=$retainedSegments " +
            "oldest_retained_ms=$oldestRetained newest_retained_ms=$newestRetained " +
            "flush_ok=$flushed export_read_complete=$complete export_complete=$exportComplete " +
            "export_read_failure=$readFailure " +
            "drop_markers=$droppedMarkers dropped_events_reported=$droppedReported " +
            "unreported_drops=$unreportedDrops pending_events=$queuedEvents loss_detected=$lossDetected " +
            "partial_drop_ranges=$partialDropRanges legacy_drop_markers=$legacyDropMarkers " +
            "legacy_drops_after_window=$legacyDropsOutsideWindow " +
            "loss_attribution_uncertain=$lossAttributionUncertain " +
            "in_flight_events=${finalActivity.inFlight} writer_busy=$writerBusy " +
            "concurrent_submissions=$concurrentSubmissions " +
            "instance_accepted_submissions=${finalActivity.accepted} " +
            "instance_rejected_submissions=${finalActivity.rejected} " +
            "instance_synced_events=${finalActivity.synced} " +
            "instance_failed_append_events=${finalActivity.failed} " +
            "instance_revoked_events=${finalActivity.revoked} " +
            "capture_start_seen=$captureStartSeen capture_stop_seen=$captureStopSeen " +
            "window_start_before_retained=$windowStartBeforeRetained"
    }

    // Lifetime of this writer instance, not a count of retained records or a capture-window delta.
    private data class WriterActivity(
        val revision: Long,
        val pending: Int,
        val inFlight: Int,
        val accepted: Long,
        val rejected: Long,
        val synced: Long,
        val failed: Long,
        val revoked: Long,
    )

    private fun writerActivity(): WriterActivity = synchronized(pendingLock) {
        WriterActivity(
            submissionRevision,
            pendingEvents.size,
            inFlightEvents,
            acceptedSubmissions,
            rejectedSubmissions,
            syncedEvents.get(),
            failedAppendEvents.get(),
            revokedEvents.get(),
        )
    }

    override fun close() {
        if (closed.compareAndSet(0, 1)) {
            flush()
            if (ownsWriterExecutor) writerExecutor.shutdown()
        }
    }

    private fun submitFlushTask(deadlineNanos: Long): Future<Boolean>? {
        while (System.nanoTime() <= deadlineNanos) {
            try {
                return writerExecutor.submit(
                    Callable {
                        var dropped = DroppedEvents()
                        try {
                            if (!isEnabled()) {
                                droppedEvents.set(DroppedEvents())
                                true
                            } else {
                                dropped = droppedEvents.getAndSet(DroppedEvents())
                                if (dropped.count == 0L) {
                                    true
                                } else {
                                    when (
                                        appendRecords(
                                            listOf(encodeDroppedRecord(dropped, clockMillis().coerceAtLeast(0))),
                                        )
                                    ) {
                                        AppendResult.WRITTEN -> true
                                        AppendResult.DISABLED -> {
                                            droppedEvents.set(DroppedEvents())
                                            true
                                        }
                                        AppendResult.FAILED -> {
                                            rememberDrops(dropped)
                                            false
                                        }
                                    }
                                }
                            }
                        } catch (_: RuntimeException) {
                            if (dropped.count > 0 && isEnabled()) rememberDrops(dropped)
                            false
                        }
                    },
                )
            } catch (_: RejectedExecutionException) {
                if (System.nanoTime() >= deadlineNanos) return null
                try {
                    Thread.sleep(2)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
            }
        }
        return null
    }

    private fun appendRecords(records: List<String>): AppendResult = try {
        withRootLock {
            if (!isEnabled()) return@withRootLock AppendResult.DISABLED
            val now = clockMillis().coerceAtLeast(0)
            pruneExpired(now)
            appendBatch(records, now)
        }
    } catch (_: Exception) {
        AppendResult.FAILED
    }

    private fun appendBatch(records: List<String>, now: Long): AppendResult {
        val encoded = records.map { (it + "\n").toByteArray(StandardCharsets.UTF_8) }
        val batchBytes = encoded.sumOf { it.size.toLong() }
        if (batchBytes > maxBytes) return AppendResult.FAILED
        instanceDirectory.mkdirs()
        val day = (now / MILLIS_PER_DAY).toString().padStart(6, '0')
        val candidates = instanceDirectory.listFiles { file -> file.isFile && file.name.startsWith("segment-$day-") }
            .orEmpty()
            .sortedBy { it.name }
        val segmentLimit = minOf(SEGMENT_BYTES, maxBytes)
        val existingSegments = segmentFiles()
        val totalBytes = existingSegments.sumOf(File::length)
        val requiresEviction = totalBytes + batchBytes > maxBytes
        var target = if (requiresEviction) {
            null
        } else {
            candidates.lastOrNull()?.takeIf {
                it.length() + batchBytes <=
                    segmentLimit
            }
        }
        if (target == null) {
            val nextIndex =
                candidates.maxOfOrNull { it.name.substringAfterLast('-').substringBefore('.').toIntOrNull() ?: -1 }
                    ?.plus(1)
                    ?: 0
            target = File(
                instanceDirectory,
                "segment-$day-${now.toString().padStart(13, '0')}-${nextIndex.toString().padStart(4, '0')}.jsonl",
            )
        }
        val createdTarget = !target.exists()
        if (createdTarget) target.createNewFile()
        if (!pruneToCap(target, batchBytes)) {
            if (createdTarget) target.delete()
            pruneEmptyInstanceDirectories()
            return AppendResult.FAILED
        }
        if (!isEnabled()) {
            if (createdTarget) target.delete()
            pruneEmptyInstanceDirectories()
            return AppendResult.DISABLED
        }
        FileOutputStream(target, true).use { output ->
            encoded.forEach { bytes -> output.write(bytes) }
            output.fd.sync()
        }
        return AppendResult.WRITTEN
    }

    private fun pruneExpired(now: Long) {
        val threshold = now - maxAgeMillis
        segmentFiles().forEach { file ->
            val segmentTime = file.name.substringAfter("segment-").split('-').getOrNull(1)?.toLongOrNull()
            if (segmentTime == null || segmentTime < threshold) file.delete()
        }
        pruneEmptyInstanceDirectories()
    }

    /** Removes oldest JSONL segments until size and file-count limits can accommodate the write. */
    private fun pruneToCap(protectedFile: File?, additionalBytes: Long): Boolean {
        val files = segmentFiles().sortedBy { it.name }
        var total = files.sumOf(File::length)
        var remainingFiles = files.size
        for (file in files) {
            if (total + additionalBytes <= maxBytes && remainingFiles <= MAX_SEGMENT_FILES) break
            if (protectedFile != null && file.absolutePath == protectedFile.absolutePath) continue
            val length = file.length()
            if (file.delete()) {
                total -= length
                remainingFiles--
            }
        }
        pruneEmptyInstanceDirectories()
        return total + additionalBytes <= maxBytes && remainingFiles <= MAX_SEGMENT_FILES
    }

    /** Deletes only empty store-owned directories directly below the injected history root. */
    private fun pruneEmptyInstanceDirectories() {
        rootDirectory.listFiles { file -> file.isDirectory && file.name.startsWith(INSTANCE_DIRECTORY_PREFIX) }
            .orEmpty()
            .forEach { directory ->
                if (directory.list()?.isEmpty() == true) directory.delete()
            }
    }

    private fun segmentFiles(): List<File> = rootDirectory.walkTopDown()
        .filter { it.isFile && it.extension == "jsonl" && it.name.startsWith("segment-") }
        .toList()

    private fun isEnabled(): Boolean = try {
        persistenceEnabled()
    } catch (_: RuntimeException) {
        false
    }

    private fun isValidRecord(line: String): Boolean = runCatching {
        val record = json.parseToJsonElement(line).jsonObject
        val schemaVersion = record["schemaVersion"] as? JsonPrimitive ?: return false
        if (schemaVersion.isString || schemaVersion.intOrNull != SCHEMA_VERSION) return false
        val recordType = record["recordType"] as? JsonPrimitive ?: return false
        recordType.isString && recordType.content in SUPPORTED_RECORD_TYPES
    }.getOrDefault(false)

    private fun <T> withRootLock(block: () -> T): T {
        val acquiredLocally = try {
            rootLock.tryLock(lockTimeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!acquiredLocally) throw TimeoutException("Diagnostic history lock unavailable")
        return try {
            rootDirectory.mkdirs()
            val lockFile = File(rootDirectory, LOCK_FILE_NAME)
            FileChannel.open(
                lockFile.toPath(),
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
            ).use { channel ->
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(lockTimeoutMillis)
                var lock: java.nio.channels.FileLock? = try {
                    channel.tryLock()
                } catch (_: OverlappingFileLockException) {
                    null
                }
                while (lock == null && System.nanoTime() < deadline) {
                    try {
                        Thread.sleep(2)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw java.io.IOException("Diagnostic history lock interrupted")
                    }
                    lock = try {
                        channel.tryLock()
                    } catch (_: OverlappingFileLockException) {
                        null
                    }
                }
                val acquired = lock ?: throw TimeoutException("Diagnostic history lock unavailable")
                acquired.use { block() }
            }
        } finally {
            rootLock.unlock()
        }
    }

    private fun rememberDrops(dropped: DroppedEvents) {
        droppedEvents.updateAndGet { it.merge(dropped) }
    }

    private fun encodeDroppedRecord(dropped: DroppedEvents, timestamp: Long): String = json.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("schemaVersion", SCHEMA_VERSION)
            put("recordType", "dropped_events")
            put("timestampMillis", timestamp)
            put("count", dropped.count)
            dropped.firstMillis?.let { put("firstDroppedTimestampMillis", it) }
            dropped.lastMillis?.let { put("lastDroppedTimestampMillis", it) }
        },
    )

    companion object {
        private const val SCHEMA_VERSION = 2
        private const val MILLIS_PER_DAY = 24L * 60 * 60 * 1_000
        private const val SEGMENT_BYTES = 1024L * 1024
        private const val DEFAULT_MAX_BYTES = 5L * 1024 * 1024
        private const val DEFAULT_MAX_AGE_MILLIS = 3L * MILLIS_PER_DAY
        private const val DEFAULT_QUEUE_CAPACITY = 2_048
        private const val MAX_BATCH_EVENTS = 32
        private const val DEFAULT_FLUSH_TIMEOUT_MILLIS = 5_000L
        private const val LOCK_TIMEOUT_MILLIS = 250L
        private const val MAX_SEGMENT_FILES = 1024
        private const val LOCK_FILE_NAME = ".structured-diagnostics.lock"
        private const val INSTANCE_DIRECTORY_PREFIX = "instance-"
        private val SUPPORTED_RECORD_TYPES = setOf("event", "dropped_events")
        private val EXPORT_TIMESTAMP =
            Regex("""^\{"schemaVersion":2,"recordType":"(?:event|dropped_events)","timestampMillis":(\d+),""")

        private val EXPORT_DROP_COUNT = Regex(""""count":(\d+)""")
        private val EXPORT_DROP_START = Regex(""""firstDroppedTimestampMillis":(\d+)""")
        private val EXPORT_DROP_END = Regex(""""lastDroppedTimestampMillis":(\d+)""")

        // The application has two fixed roots. Serialize instances of the same
        // root, never an unrelated catalog export or runtime append.
        private val ROOT_LOCKS = ConcurrentHashMap<String, ReentrantLock>()
        private val runtimeExecutor: ExecutorService by lazy { newLaneExecutor("runtime") }
        private val catalogExecutor: ExecutorService by lazy { newLaneExecutor("catalog") }

        private fun newLaneExecutor(lane: String): ExecutorService =
            ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                ArrayBlockingQueue(DEFAULT_QUEUE_CAPACITY),
                ThreadFactory { runnable ->
                    Thread(runnable, "tsuzuki-diagnostics-$lane-writer").apply { isDaemon = true }
                },
                ThreadPoolExecutor.AbortPolicy(),
            )
    }
}

private data class DroppedEvents(
    val count: Long = 0,
    val firstMillis: Long? = null,
    val lastMillis: Long? = null,
) {
    fun merge(other: DroppedEvents): DroppedEvents = DroppedEvents(
        count = count + minOf(other.count, Long.MAX_VALUE - count),
        firstMillis = listOfNotNull(firstMillis, other.firstMillis).minOrNull(),
        lastMillis = listOfNotNull(lastMillis, other.lastMillis).maxOrNull(),
    )

    companion object {
        fun from(events: Collection<SanitizedStructuredDiagnosticEvent>): DroppedEvents = DroppedEvents(
            count = events.size.toLong(),
            firstMillis = events.minOfOrNull { it.timestampMillis },
            lastMillis = events.maxOfOrNull { it.timestampMillis },
        )
    }
}

private enum class AppendResult {
    WRITTEN,
    DISABLED,
    FAILED,
}

/** Single public codec for sanitized event JSON used by history and safe diagnostics output. */
object StructuredDiagnosticHistoryJson {

    private val json = Json { explicitNulls = false }

    fun serialize(event: SanitizedStructuredDiagnosticEvent): String = json.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("schemaVersion", event.schemaVersion)
            put("recordType", "event")
            put("timestampMillis", event.timestampMillis)
            put("severity", event.severity.name)
            put("subsystem", event.subsystem.name)
            put("name", event.name.name.lowercase())
            put("sessionId", event.sessionId)
            event.workflowId?.let { put("workflowId", it) }
            event.operationId?.let { put("operationId", it) }
            event.parentOperationId?.let { put("parentOperationId", it) }
            event.workflow?.let { put("workflow", it.name.lowercase()) }
            put("stage", event.stage.name.lowercase())
            put("outcome", event.outcome.name.lowercase())
            event.durationMillis?.let { put("durationMillis", it) }
            event.attempt?.let { put("attempt", it) }
            put("attributes", encodeAttributes(event.attributes))
        },
    )

    private fun encodeAttributes(attributes: Map<DiagnosticAttribute, DiagnosticAttributeValue>) = buildJsonObject {
        attributes.toSortedMap(compareBy { it.name }).forEach { (key, value) ->
            put(key.name.lowercase(), encodeAttribute(value))
        }
    }

    private fun encodeAttribute(value: DiagnosticAttributeValue) = buildJsonObject {
        when (value) {
            is DiagnosticAttributeValue.Number -> {
                put("type", "number")
                put("value", value.value)
            }
            is DiagnosticAttributeValue.Flag -> {
                put("type", "flag")
                put("value", value.value)
            }
            is DiagnosticAttributeValue.Text -> {
                put("type", "text")
                put("value", value.value)
            }
            is DiagnosticAttributeValue.Code -> {
                put("type", "code")
                put("value", value.value.toString())
            }
        }
    }
}
