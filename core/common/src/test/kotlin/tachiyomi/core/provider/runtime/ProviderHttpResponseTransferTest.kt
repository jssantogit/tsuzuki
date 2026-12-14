package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class ProviderHttpResponseTransferTest {

    @Test
    fun `large envelope round trips without splitting surrogate pairs or replaying terminal tokens`() = runBlocking {
        val transfer = ProviderHttpResponseTransfer()
        val body = "x".repeat(ProviderHttpResponseTransfer.CHUNK_CHARS - 1) + "😀" + "y".repeat(300_000)
        val start = transfer.start(body)
        val token = start.split(':')[1]
        runCatching { transfer.read(token, 1) }.isFailure shouldBe true
        val result = ProviderHttpResponseTransfer.receive(
            start,
            read = { id, offset ->
                transfer.read(id, offset).also { Character.isHighSurrogate(it.last()) shouldBe false }
            },
            discard = transfer::discard,
        )
        result shouldBe body
        runCatching { transfer.read(token, 0) }.isFailure shouldBe true
    }

    @Test
    fun `inline transfer and invocation isolation are bounded`() = runBlocking {
        val transfer = ProviderHttpResponseTransfer()
        ProviderHttpResponseTransfer.receive(transfer.start("abc"), { _, _ -> error("unexpected") }, {}) shouldBe "abc"
        val start = transfer.start("x".repeat(300_000))
        val token = start.split(':')[1]
        runCatching { ProviderHttpResponseTransfer().read(token, 0) }.isFailure shouldBe true
        transfer.close()
        runCatching { transfer.read(token, 0) }.isFailure shouldBe true
        runCatching { transfer.start("abc") }.isFailure shouldBe true
    }

    @Test
    fun `malformed chunk discards the pending transfer`() = runBlocking {
        val transfer = ProviderHttpResponseTransfer()
        val start = transfer.start("x".repeat(300_000))
        val token = start.split(':')[1]
        runCatching {
            ProviderHttpResponseTransfer.receive(start, { _, _ -> "x" }, transfer::discard)
        }.isFailure shouldBe true
        runCatching { transfer.read(token, 0) }.isFailure shouldBe true
    }
}
