package tachiyomi.data.tsuzuki.diagnostics

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticSanitizer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class StructuredDiagnosticHistoryTest {

    @TempDir
    lateinit var temporaryDirectory: Path

    @Test
    fun `streaming export reports actual retained range and honors capture boundaries`() {
        val history = history(temporaryDirectory.resolve("streaming").toFile())
        history.submit(safeEvent(timestamp = 10))
        history.submit(safeEvent(timestamp = 20))
        history.submit(safeEvent(timestamp = 30))
        val output = StringBuilder()
        val report = history.exportTo(output, 15, 25)
        output.lines().filter(String::isNotBlank).size shouldBe 1
        output.contains("\"timestampMillis\":20") shouldBe true
        output.contains("\"timestampMillis\":10") shouldBe false
        report.contains("records=1 first_ms=20 last_ms=20") shouldBe true
        report.contains("export_complete=true") shouldBe true
        report.contains("oldest_retained_ms=10 newest_retained_ms=30") shouldBe true
        report.contains("loss_detected=false") shouldBe true
        history.close()
    }

    @Test
    fun `only sanitized events are persisted and history survives reopening`() {
        val directory = temporaryDirectory.resolve("history").toFile()
        val history = history(directory)

        history.submit(safeEvent(timestamp = 1_000L))
        history.flush() shouldBe true
        history.close()

        val reopened = history(directory)
        val snapshot = reopened.snapshot()
        snapshot.contains("source_search_completed") shouldBe true
        snapshot.contains("schemaVersion") shouldBe true
        snapshot.contains("Authorization") shouldBe false
        snapshot.contains("secret-token") shouldBe false
        reopened.close()
    }

    @Test
    fun `clear removes persisted history across reopened instances`() {
        val directory = temporaryDirectory.resolve("clear-history").toFile()
        val history = history(directory)
        history.submit(safeEvent(timestamp = 1_000L))
        history.flush() shouldBe true
        history.snapshot().isNotBlank() shouldBe true

        history.clear() shouldBe true
        history.snapshot() shouldBe ""
        history.close()

        history(directory).use { reopened ->
            reopened.snapshot() shouldBe ""
        }
    }

    @Test
    fun `expired segments are removed across reopened instances`() {
        val directory = temporaryDirectory.resolve("history").toFile()
        val maxAgeMillis = 3L * 24 * 60 * 60 * 1_000
        val cap = maxBytesForTwoRecords()

        val old = history(directory, now = 10_000L, maxAgeMillis = maxAgeMillis, maxBytes = cap)
        old.submit(safeEvent(timestamp = 10_000L))
        old.flush() shouldBe true
        old.close()

        val retained = history(directory, now = 10_000L + maxAgeMillis + 1, maxAgeMillis = maxAgeMillis, maxBytes = cap)
        retained.submit(safeEvent(timestamp = 10_000L + maxAgeMillis + 1))
        retained.flush() shouldBe true
        retained.close()
        history(directory, now = 10_000L + maxAgeMillis + 1, maxAgeMillis = maxAgeMillis, maxBytes = cap)
            .use { reopened ->
                val snapshot = reopened.snapshot()
                snapshot.contains("\"timestampMillis\":259210001") shouldBe true
                snapshot.contains("\"timestampMillis\":10000") shouldBe false
            }
    }

    @Test
    fun `snapshot removes expired records without a new submission`() {
        val directory = temporaryDirectory.resolve("retention-without-write").toFile()
        val maxAgeMillis = 3L * 24 * 60 * 60 * 1_000
        val original = history(directory, now = 10_000L, maxAgeMillis = maxAgeMillis)
        original.submit(safeEvent(timestamp = 10_000L))
        original.flush() shouldBe true
        original.close()

        val reopened = history(directory, now = 10_000L + maxAgeMillis + 1, maxAgeMillis = maxAgeMillis)
        reopened.snapshot() shouldBe ""
        reopened.close()
    }

    @Test
    fun `retention removes empty instance directories across reopen cycles`() {
        val directory = temporaryDirectory.resolve("empty-instance-cleanup").toFile()

        repeat(20) { index ->
            val now = index * 1_000L
            val reopened = history(directory, now = now, maxAgeMillis = 500L, maxBytes = 700L)
            reopened.submit(safeEvent(timestamp = now))
            reopened.flush() shouldBe true
            reopened.close()
        }

        directory.listFiles { file -> file.isDirectory && file.name.startsWith("instance-") }
            .orEmpty()
            .size shouldBe 1
    }

    @Test
    fun `byte cap evicts oldest records across instance directories`() {
        val directory = temporaryDirectory.resolve("byte-cap").toFile()
        val cap = maxBytesForTwoRecords()
        val first = history(directory, now = 100L, maxBytes = cap)
        first.submit(safeEvent(timestamp = 101))
        first.flush() shouldBe true
        first.close()

        val second = history(directory, now = 200L, maxBytes = cap)
        second.submit(safeEvent(timestamp = 201))
        second.flush() shouldBe true
        second.close()

        val third = history(directory, now = 300L, maxBytes = cap)
        third.submit(safeEvent(timestamp = 301))
        third.flush() shouldBe true
        val snapshot = third.snapshot()
        snapshot.contains("\"timestampMillis\":101") shouldBe false
        snapshot.contains("\"timestampMillis\":301") shouldBe true
        val retainedBytes = directory.walkTopDown()
            .filter { it.isFile && it.extension == "jsonl" }
            .sumOf { it.length() }
        (retainedBytes <= cap) shouldBe true
        third.close()
    }

    @Test
    fun `byte cap preserves newest records when one instance rotates segments`() {
        val directory = temporaryDirectory.resolve("same-instance-byte-cap").toFile()
        val cap = maxBytesForTwoRecords()
        val history = history(directory, now = 100L, maxBytes = cap)

        history.submit(safeEvent(timestamp = 101))
        history.submit(safeEvent(timestamp = 102))
        history.submit(safeEvent(timestamp = 103))

        history.flush() shouldBe true
        val snapshot = history.snapshot()
        snapshot.contains("\"timestampMillis\":101") shouldBe false
        snapshot.contains("\"timestampMillis\":103") shouldBe true
        val retainedBytes = directory.walkTopDown()
            .filter { it.isFile && it.extension == "jsonl" }
            .sumOf { it.length() }
        (retainedBytes <= cap) shouldBe true
        history.close()
    }

    @Test
    fun `oldest-first cap eviction works across interleaved live instances`() {
        val directory = temporaryDirectory.resolve("interleaved-instances").toFile()
        val clock = AtomicLong(100L)
        val cap = maxBytesForTwoRecords()
        val first = history(directory, maxBytes = cap, clockMillis = clock::get)
        val second = history(directory, maxBytes = cap, clockMillis = clock::get)

        first.submit(safeEvent(timestamp = 100L))
        first.flush() shouldBe true
        clock.set(200L)
        second.submit(safeEvent(timestamp = 200L))
        second.flush() shouldBe true
        clock.set(300L)
        first.submit(safeEvent(timestamp = 300L))
        first.flush() shouldBe true

        val snapshot = first.snapshot()
        snapshot.contains("\"timestampMillis\":100") shouldBe false
        snapshot.contains("\"timestampMillis\":200") shouldBe true
        snapshot.contains("\"timestampMillis\":300") shouldBe true
        first.close()
        second.close()
    }

    @Test
    fun `queue saturation is nonfatal and records dropped event count`() {
        val blockerStarted = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        val executor = singleThreadExecutor(queueCapacity = 1)
        executor.execute {
            blockerStarted.countDown()
            releaseBlocker.await(5, TimeUnit.SECONDS)
        }
        blockerStarted.await(5, TimeUnit.SECONDS) shouldBe true
        val history = history(
            temporaryDirectory.resolve("overflow").toFile(),
            executor = executor,
            maxPendingEvents = 1,
        )

        history.submitWithReceipt(safeEvent(timestamp = 10)) shouldBe DiagnosticHistorySubmission.QUEUED
        history.submitWithReceipt(safeEvent(timestamp = 11)) shouldBe DiagnosticHistorySubmission.QUEUE_FULL
        history.submitWithReceipt(safeEvent(timestamp = 12)) shouldBe DiagnosticHistorySubmission.QUEUE_FULL
        releaseBlocker.countDown()

        history.flush() shouldBe true
        val snapshot = history.snapshot()
        snapshot.contains("dropped_events") shouldBe true
        snapshot.contains("\"count\":2") shouldBe true
        val report = history.exportTo(StringBuilder(), null, null)
        report.contains("dropped_events_reported=2") shouldBe true
        report.contains("export_complete=false") shouldBe true
        report.contains("loss_detected=true") shouldBe true
        report.contains("instance_accepted_submissions=1") shouldBe true
        report.contains("instance_rejected_submissions=2") shouldBe true
        report.contains("instance_synced_events=1") shouldBe true
        report.contains("instance_failed_append_events=0") shouldBe true
        history.close()
        history.submitWithReceipt(safeEvent(timestamp = 13)) shouldBe DiagnosticHistorySubmission.CLOSED
        executor.shutdownNow()
    }

    @Test
    fun `executor rejection has a nonfatal receipt and remains visible in export`() {
        val executor = singleThreadExecutor(queueCapacity = 1)
        val blockerStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val store = history(
            temporaryDirectory.resolve("rejected-executor").toFile(),
            executor = executor,
        )
        try {
            executor.execute {
                blockerStarted.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            blockerStarted.await(5, TimeUnit.SECONDS) shouldBe true
            executor.execute {}
            store.submitWithReceipt(safeEvent(timestamp = 10)) shouldBe DiagnosticHistorySubmission.WRITER_REJECTED
            release.countDown()
            store.flush() shouldBe true

            val report = store.exportTo(StringBuilder(), null, null)
            report.contains("instance_accepted_submissions=0") shouldBe true
            report.contains("instance_rejected_submissions=1") shouldBe true
            report.contains("instance_synced_events=0") shouldBe true
            report.contains("dropped_events_reported=1") shouldBe true
            report.contains("export_complete=false") shouldBe true
        } finally {
            release.countDown()
            store.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `catalog writer cannot starve runtime writer even during a blocked catalog append`() {
        val catalogInsideWrite = CountDownLatch(1)
        val releaseCatalog = CountDownLatch(1)
        val caller = Thread.currentThread()
        val catalog = StructuredDiagnosticHistory(
            directory = temporaryDirectory.resolve("catalog-lane").toFile(),
            persistenceEnabled = {
                if (Thread.currentThread() != caller &&
                    Thread.currentThread().name == "tsuzuki-diagnostics-catalog-writer"
                ) {
                    catalogInsideWrite.countDown()
                    releaseCatalog.await(10, TimeUnit.SECONDS)
                }
                true
            },
            catalogLane = true,
        )
        val runtime = StructuredDiagnosticHistory(
            directory = temporaryDirectory.resolve("runtime-lane").toFile(),
            persistenceEnabled = { true },
        )
        try {
            catalog.submit(safeEvent(timestamp = System.currentTimeMillis()))
            catalogInsideWrite.await(5, TimeUnit.SECONDS) shouldBe true
            runtime.submit(safeEvent(timestamp = System.currentTimeMillis()))
            runtime.flush(2_000) shouldBe true
            runtime.snapshot().contains("source_search_completed") shouldBe true
        } finally {
            releaseCatalog.countDown()
            catalog.close()
            runtime.close()
        }
    }

    @Test
    fun `separate roots can append while another root holds its persistence lock`() {
        val catalogInsideWrite = CountDownLatch(1)
        val releaseCatalog = CountDownLatch(1)
        val catalog = history(
            temporaryDirectory.resolve("locked-catalog").toFile(),
            clockMillis = {
                catalogInsideWrite.countDown()
                releaseCatalog.await(10, TimeUnit.SECONDS)
                100L
            },
        )
        val runtime = history(temporaryDirectory.resolve("unlocked-runtime").toFile())
        try {
            catalog.submit(safeEvent(timestamp = 10))
            catalogInsideWrite.await(5, TimeUnit.SECONDS) shouldBe true
            runtime.submit(safeEvent(timestamp = 20))
            runtime.flush(2_000) shouldBe true
            runtime.snapshot().contains("source_search_completed") shouldBe true
        } finally {
            releaseCatalog.countDown()
            catalog.close()
            runtime.close()
        }
    }

    @Test
    fun `bounded writer batches a burst without dropping accepted events`() {
        val directory = temporaryDirectory.resolve("batch-burst").toFile()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val executor = singleThreadExecutor(queueCapacity = 1)
        executor.execute {
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        started.await(5, TimeUnit.SECONDS) shouldBe true
        val history = history(directory, executor = executor, maxPendingEvents = 256)
        repeat(200) { index -> history.submit(safeEvent(timestamp = index.toLong() + 1)) }
        release.countDown()

        history.flush() shouldBe true
        val snapshot = history.snapshot()
        snapshot.lineSequence().count { it.contains("\"recordType\":\"event\"") } shouldBe 200
        snapshot.contains("dropped_events") shouldBe false
        history.close()
        executor.shutdownNow()
    }

    @Test
    fun `storage failure does not escape submission flush or export`() {
        val blockedFile = temporaryDirectory.resolve("not-a-directory").toFile().apply { writeText("file") }
        val history = history(blockedFile.resolve("history"))

        history.submit(safeEvent(timestamp = 1))
        history.flush() shouldBe false
        history.snapshot() shouldBe ""
        history.close()
    }

    @Test
    fun `incognito disables persistence at submission and when queued work drains`() {
        val directory = temporaryDirectory.resolve("incognito").toFile()
        val enabled = AtomicBoolean(false)
        val disabledAtSubmission = history(directory, persistenceEnabled = enabled::get)
        disabledAtSubmission.submitWithReceipt(safeEvent(timestamp = 1)) shouldBe DiagnosticHistorySubmission.DISABLED
        disabledAtSubmission.flush() shouldBe true
        disabledAtSubmission.snapshot() shouldBe ""
        disabledAtSubmission.close()

        enabled.set(true)
        val blockerStarted = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        val executor = singleThreadExecutor(queueCapacity = 2)
        executor.execute {
            blockerStarted.countDown()
            releaseBlocker.await(5, TimeUnit.SECONDS)
        }
        blockerStarted.await(5, TimeUnit.SECONDS) shouldBe true
        val caller = Thread.currentThread()
        val writerCheckedGate = CountDownLatch(1)
        val queued = history(
            directory,
            persistenceEnabled = {
                if (Thread.currentThread() != caller) writerCheckedGate.countDown()
                enabled.get()
            },
            executor = executor,
        )
        queued.submit(safeEvent(timestamp = 2))
        enabled.set(false)
        releaseBlocker.countDown()
        writerCheckedGate.await(5, TimeUnit.SECONDS) shouldBe true
        executor.submit(java.util.concurrent.Callable { Unit }).get(5, TimeUnit.SECONDS)

        queued.flush() shouldBe true
        queued.snapshot() shouldBe ""
        enabled.set(true)
        val report = queued.exportTo(StringBuilder(), null, null)
        report.contains("instance_accepted_submissions=1") shouldBe true
        report.contains("instance_synced_events=0") shouldBe true
        report.contains("instance_revoked_events=1") shouldBe true
        report.contains("dropped_events_reported=0") shouldBe true
        queued.close()
        executor.shutdownNow()
    }

    @Test
    fun `incognito enabled while writer waits for root lock prevents append`() {
        val directory = temporaryDirectory.resolve("incognito-lock-append").toFile().apply { mkdirs() }
        val lockChannel = FileChannel.open(
            directory.resolve(".structured-diagnostics.lock").toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        )
        val heldLock = lockChannel.lock()
        val caller = Thread.currentThread()
        val writerStarted = CountDownLatch(1)
        val writerCheckedGate = CountDownLatch(1)
        val writerGateChecks = AtomicInteger(0)
        val enabled = AtomicBoolean(true)
        val executor = singleThreadExecutor(queueCapacity = 2)
        val history = history(
            directory,
            persistenceEnabled = {
                val enabledAtCheck = enabled.get()
                if (Thread.currentThread() != caller) {
                    when (writerGateChecks.incrementAndGet()) {
                        1 -> writerStarted.countDown()
                        2 -> writerCheckedGate.countDown()
                    }
                }
                enabledAtCheck
            },
            executor = executor,
            lockTimeoutMillis = 2_000L,
        )

        try {
            history.submit(safeEvent(timestamp = 1))
            writerStarted.await(5, TimeUnit.SECONDS) shouldBe true
            enabled.set(false)
        } finally {
            heldLock.release()
            lockChannel.close()
        }

        writerCheckedGate.await(5, TimeUnit.SECONDS) shouldBe true
        executor.submit(java.util.concurrent.Callable { Unit }).get(5, TimeUnit.SECONDS)
        writerGateChecks.get() shouldBe 2
        directory.walkTopDown().filter { it.isFile && it.extension == "jsonl" }.count() shouldBe 0
        history.close()
        executor.shutdownNow()
    }

    @Test
    fun `incognito enabled while snapshot waits for root lock returns no history`() {
        val directory = temporaryDirectory.resolve("incognito-lock-snapshot").toFile().apply { mkdirs() }
        val enabled = AtomicBoolean(true)
        val snapshotThread = java.util.concurrent.atomic.AtomicReference<Thread?>()
        val snapshotCheckedGate = CountDownLatch(1)
        val snapshotGateChecks = AtomicInteger(0)
        val history = history(
            directory,
            persistenceEnabled = {
                val enabledAtCheck = enabled.get()
                if (Thread.currentThread() == snapshotThread.get() && snapshotGateChecks.incrementAndGet() == 2) {
                    snapshotCheckedGate.countDown()
                }
                enabledAtCheck
            },
            lockTimeoutMillis = 2_000L,
        )
        history.submit(safeEvent(timestamp = 1))
        history.flush() shouldBe true

        val lockChannel = FileChannel.open(
            directory.resolve(".structured-diagnostics.lock").toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        )
        val heldLock = lockChannel.lock()
        val result = java.util.concurrent.FutureTask<String> { history.snapshot() }
        val snapshotWorker = Thread(result, "structured-diagnostic-snapshot-test").apply { isDaemon = true }
        snapshotThread.set(snapshotWorker)
        snapshotWorker.start()
        try {
            snapshotCheckedGate.await(5, TimeUnit.SECONDS) shouldBe true
            enabled.set(false)
        } finally {
            heldLock.release()
            lockChannel.close()
        }

        result.get(5, TimeUnit.SECONDS) shouldBe ""
        snapshotGateChecks.get() shouldBe 3
        history.close()
    }

    @Test
    fun `writer failure is recorded and later events still persist`() {
        val directory = temporaryDirectory.resolve("writer-failure").toFile()
        val failClock = AtomicBoolean(true)
        val history = history(directory, clockMillis = {
            if (failClock.get()) throw IllegalStateException("clock unavailable")
            100L
        })

        history.submitWithReceipt(safeEvent(timestamp = 1)) shouldBe DiagnosticHistorySubmission.QUEUED
        history.flush() shouldBe false
        failClock.set(false)
        history.submit(safeEvent(timestamp = 2))
        history.flush() shouldBe true

        val snapshot = history.snapshot()
        snapshot.contains("dropped_events") shouldBe true
        snapshot.contains("\"count\":1") shouldBe true
        snapshot.contains("\"timestampMillis\":2") shouldBe true
        val report = history.exportTo(StringBuilder(), null, null)
        report.contains("instance_accepted_submissions=2") shouldBe true
        report.contains("instance_synced_events=1") shouldBe true
        report.contains("instance_failed_append_events=1") shouldBe true
        report.contains("export_complete=false") shouldBe true
        history.close()
    }

    @Test
    fun `snapshot accepts only supported history schema and record types`() {
        val directory = temporaryDirectory.resolve("schema-filter").toFile()
        val instanceDirectory = directory.resolve("instance-fixture").apply { mkdirs() }
        val segment = instanceDirectory.resolve("segment-000000-0000000000100-0000.jsonl")
        segment.writeText(
            listOf(
                """{"schemaVersion":2,"recordType":"event","marker":"supported_event"}""",
                """{"schemaVersion":2,"recordType":"dropped_events","marker":"supported_drop"}""",
                """{"schemaVersion":null,"recordType":null,"marker":"null_markers"}""",
                """{"schemaVersion":1,"recordType":"event","marker":"unknown_version"}""",
                """{"schemaVersion":2,"recordType":"future_record","marker":"unknown_type"}""",
                """{"schemaVersion":"2","recordType":"event","marker":"string_version"}""",
                """{"schemaVersion":2,"recordType":7,"marker":"numeric_type"}""",
                """{"schemaVersion":2,"recordType":"event","marker":"truncated""",
            ).joinToString("\n"),
        )
        val history = history(directory, now = 100L)

        val snapshot = history.snapshot()

        snapshot.contains("supported_event") shouldBe true
        snapshot.contains("supported_drop") shouldBe true
        snapshot.contains("null_markers") shouldBe false
        snapshot.contains("unknown_version") shouldBe false
        snapshot.contains("unknown_type") shouldBe false
        snapshot.contains("string_version") shouldBe false
        snapshot.contains("numeric_type") shouldBe false
        snapshot.contains("truncated") shouldBe false
        history.close()
    }

    @Test
    fun `streaming export rejects a truncated record even when its header is valid`() {
        val directory = temporaryDirectory.resolve("streaming-truncated").toFile()
        val segment = directory.resolve("instance-fixture/segment-000000-0000000000100-0000.jsonl")
        segment.parentFile.mkdirs()
        segment.writeText(
            StructuredDiagnosticHistoryJson.serialize(safeEvent(timestamp = 100)) + "\n" +
                """{"schemaVersion":2,"recordType":"event","timestampMillis":101,"name":"truncated""" + "\n",
        )
        history(directory, now = 100L).use { store ->
            val output = StringBuilder()
            val report = store.exportTo(output, null, null)
            output.lineSequence().count { it.isNotBlank() } shouldBe 1
            output.contains("truncated") shouldBe false
            report.contains("invalid_records=1") shouldBe true
            report.contains("export_complete=false") shouldBe true
        }
    }

    @Test
    fun `prolonged multi-batch capture streams retained records after reopen`() {
        val directory = temporaryDirectory.resolve("long-smoke").toFile()
        val total = 4096
        history(directory, maxPendingEvents = 256).use { store ->
            repeat(total / 128) { batch ->
                repeat(128) { index ->
                    store.submit(safeEvent(timestamp = (batch * 128 + index + 1).toLong()))
                }
                store.flush(10_000) shouldBe true
            }
        }
        history(directory).use { reopened ->
            var lines = 0
            val output = object : Appendable {
                override fun append(csq: CharSequence?): Appendable = apply {
                    lines += csq?.count { it == '\n' } ?: 0
                }

                override fun append(csq: CharSequence?, start: Int, end: Int): Appendable =
                    append(csq?.subSequence(start, end))

                override fun append(c: Char): Appendable = apply {
                    if (c == '\n') lines++
                }
            }
            val report = reopened.exportTo(output, 1L, total.toLong())
            lines shouldBe total
            report.contains("records=$total first_ms=1 last_ms=$total") shouldBe true
            report.contains("loss_detected=false") shouldBe true
            report.contains("window_start_before_retained=false") shouldBe true
        }
    }

    @Test
    fun `streaming export identifies requested window older than retained history`() {
        history(
            temporaryDirectory.resolve("retained-window").toFile(),
            now = 100L,
            maxBytes = maxBytesForTwoRecords(),
        ).use { store ->
            repeat(5) { store.submit(safeEvent(timestamp = 100L + it)) }
            store.flush() shouldBe true
            val report = store.exportTo(StringBuilder(), 100L, 104L)
            report.contains("window_start_before_retained=true") shouldBe true
        }
    }

    @Test
    fun `export flags submissions occurring while retained records are read`() {
        history(temporaryDirectory.resolve("concurrent-export").toFile()).use { store ->
            store.submit(safeEvent(timestamp = 10))
            store.flush() shouldBe true

            val submitted = AtomicBoolean(false)
            val captured = StringBuilder()
            val output = object : Appendable {
                override fun append(csq: CharSequence?): Appendable = apply {
                    if (submitted.compareAndSet(false, true)) {
                        store.submit(safeEvent(timestamp = 20))
                    }
                    captured.append(csq)
                }

                override fun append(csq: CharSequence?, start: Int, end: Int): Appendable =
                    append(csq?.subSequence(start, end))

                override fun append(c: Char): Appendable = apply {
                    captured.append(c)
                }
            }

            val report = store.exportTo(output, null, null)
            captured.contains("\"timestampMillis\":10") shouldBe true
            report.contains("concurrent_submissions=true") shouldBe true
            report.contains("export_complete=false") shouldBe true

            store.flush() shouldBe true
            val finalReport = store.exportTo(StringBuilder(), null, null)
            finalReport.contains("records=2 first_ms=10 last_ms=20") shouldBe true
            finalReport.contains("concurrent_submissions=false") shouldBe true
            finalReport.contains("export_complete=true") shouldBe true
        }
    }

    @Test
    fun `clear does not delete history when accepted writes cannot be flushed`() {
        val executor = singleThreadExecutor(queueCapacity = 8)
        val releaseWriter = CountDownLatch(1)
        val writerBlocked = CountDownLatch(1)
        val store = history(
            temporaryDirectory.resolve("failed-clear").toFile(),
            executor = executor,
        )
        try {
            store.submit(safeEvent(timestamp = 10))
            store.flush() shouldBe true
            executor.execute {
                writerBlocked.countDown()
                releaseWriter.await(5, TimeUnit.SECONDS)
            }
            writerBlocked.await(5, TimeUnit.SECONDS) shouldBe true
            store.submit(safeEvent(timestamp = 20))

            store.clear(timeoutMillis = 10) shouldBe false
            releaseWriter.countDown()
            store.flush() shouldBe true
            val retained = store.snapshot()
            retained.contains("\"timestampMillis\":10") shouldBe true
            retained.contains("\"timestampMillis\":20") shouldBe true

            store.clear() shouldBe true
            store.snapshot() shouldBe ""
        } finally {
            releaseWriter.countDown()
            store.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `delayed drop marker is exported using the lost event window`() {
        val executor = singleThreadExecutor(queueCapacity = 8)
        val blocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val store = history(
            temporaryDirectory.resolve("delayed-drop").toFile(),
            executor = executor,
            maxPendingEvents = 1,
        )
        try {
            executor.execute {
                blocked.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            blocked.await(5, TimeUnit.SECONDS) shouldBe true
            store.submit(safeEvent(timestamp = 10))
            store.submit(safeEvent(timestamp = 11))
            store.submit(safeEvent(timestamp = 12))
            release.countDown()
            store.flush() shouldBe true

            val output = StringBuilder()
            val report = store.exportTo(output, 10L, 20L)
            output.contains("\"firstDroppedTimestampMillis\":11") shouldBe true
            output.contains("\"lastDroppedTimestampMillis\":12") shouldBe true
            output.contains("\"timestampMillis\":1000") shouldBe true
            report.contains("dropped_events_reported=2") shouldBe true
            report.contains("loss_detected=true") shouldBe true
            report.contains("export_complete=false") shouldBe true

            val overlap = store.exportTo(StringBuilder(), 12L, 12L)
            overlap.contains("partial_drop_ranges=1") shouldBe true
            overlap.contains("loss_attribution_uncertain=true") shouldBe true

            val outside = store.exportTo(StringBuilder(), 21L, 30L)
            outside.contains("dropped_events_reported=0") shouldBe true
            outside.contains("loss_detected=false") shouldBe true
        } finally {
            release.countDown()
            store.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `legacy drop marker after capture end makes attribution uncertain`() {
        val directory = temporaryDirectory.resolve("legacy-drop-window").toFile()
        val segment = directory.resolve("instance-fixture/segment-000000-0000000001000-0000.jsonl")
        segment.parentFile.mkdirs()
        segment.writeText(
            """{"schemaVersion":2,"recordType":"dropped_events","timestampMillis":1000,"count":2}""" + "\n",
        )
        history(directory).use { store ->
            val report = store.exportTo(StringBuilder(), 10L, 20L)
            report.contains("legacy_drops_after_window=1") shouldBe true
            report.contains("loss_attribution_uncertain=true") shouldBe true
            report.contains("export_complete=false") shouldBe true
        }
    }

    private fun history(
        directory: java.io.File,
        now: Long = 1_000L,
        maxAgeMillis: Long = 3L * 24 * 60 * 60 * 1_000,
        maxBytes: Long = 5L * 1024 * 1024,
        persistenceEnabled: () -> Boolean = { true },
        executor: ThreadPoolExecutor? = null,
        clockMillis: () -> Long = { now },
        lockTimeoutMillis: Long = 250L,
        maxPendingEvents: Int = 128,
    ): StructuredDiagnosticHistory = if (executor == null) {
        StructuredDiagnosticHistory(
            directory = directory,
            persistenceEnabled = persistenceEnabled,
            writerExecutor = singleThreadExecutor(queueCapacity = 8),
            ownsWriterExecutor = true,
            maxBytes = maxBytes,
            maxAgeMillis = maxAgeMillis,
            clockMillis = clockMillis,
            lockTimeoutMillis = lockTimeoutMillis,
            maxPendingEvents = maxPendingEvents,
        )
    } else {
        StructuredDiagnosticHistory(
            directory = directory,
            persistenceEnabled = persistenceEnabled,
            writerExecutor = executor,
            ownsWriterExecutor = false,
            maxBytes = maxBytes,
            maxAgeMillis = maxAgeMillis,
            clockMillis = clockMillis,
            lockTimeoutMillis = lockTimeoutMillis,
            maxPendingEvents = maxPendingEvents,
        )
    }

    private fun singleThreadExecutor(queueCapacity: Int) = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        LinkedBlockingQueue(queueCapacity),
        { runnable -> Thread(runnable, "structured-diagnostic-history-test").apply { isDaemon = true } },
    )

    private fun safeEvent(timestamp: Long) = requireNotNull(
        StructuredDiagnosticSanitizer.sanitize(
            StructuredDiagnosticEvent(
                timestampMillis = timestamp,
                severity = DiagnosticSeverity.WARN,
                subsystem = DiagnosticSubsystem.SOURCE,
                name = DiagnosticEventName.SOURCE_SEARCH_COMPLETED,
                sessionId = "123e4567-e89b-12d3-a456-426614174000",
                operationId = "123e4567-e89b-12d3-a456-426614174001",
                stage = DiagnosticStage.SEARCH,
                outcome = DiagnosticOutcome.CANDIDATES,
                attributes = mapOf(
                    "candidate_count" to DiagnosticAttributeValue.Number(2),
                    "authorization" to DiagnosticAttributeValue.Text("secret-token"),
                    "search_text" to DiagnosticAttributeValue.Text("private search phrase"),
                    "url" to DiagnosticAttributeValue.Text("https://example.invalid/private"),
                ),
            ),
        ),
    )

    private fun maxBytesForTwoRecords(): Long =
        (StructuredDiagnosticHistoryJson.serialize(safeEvent(timestamp = 100L)).toByteArray().size + 1L) * 2L
}
