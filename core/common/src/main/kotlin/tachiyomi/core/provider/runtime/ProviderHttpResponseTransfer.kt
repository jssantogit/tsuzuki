package tachiyomi.core.provider.runtime

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.UUID

/**
 * Per-invocation, one-way HTTP envelope transfer. No script-visible handles, disk files,
 * extra network requests or larger Binder transactions. A read is sequential and one-use.
 */
class ProviderHttpResponseTransfer : AutoCloseable {
    private data class Pending(val value: String, var offset: Int = 0)
    private val pending = mutableMapOf<String, Pending>()
    private var retainedChars = 0
    private var closed = false

    @Synchronized
    fun start(value: String): String {
        check(!closed) { "HTTP transfer closed" }
        require(value.length in 1..ProviderHttpProtocol.MAX_INVENTORY_JSON_CHARS)
        if (value.length <= CHUNK_CHARS) return "I$value"
        check(pending.size < MAX_PENDING && retainedChars + value.length <= MAX_RETAINED_CHARS) {
            "HTTP transfer budget exceeded"
        }
        val token = UUID.randomUUID().toString()
        pending[token] = Pending(value)
        retainedChars += value.length
        return "C:$token:${value.length}"
    }

    @Synchronized
    fun read(token: String, offset: Int): String {
        check(!closed) { "HTTP transfer closed" }
        val item = checkNotNull(pending[token]) { "HTTP transfer unavailable" }
        require(offset == item.offset) { "HTTP transfer offset mismatch" }
        var end = (offset + CHUNK_CHARS).coerceAtMost(item.value.length)
        if (end < item.value.length && Character.isHighSurrogate(item.value[end - 1])) end--
        val chunk = item.value.substring(offset, end)
        item.offset = end
        if (end == item.value.length) discard(token)
        return chunk
    }

    @Synchronized
    fun discard(token: String) {
        pending.remove(token)?.let { retainedChars -= it.value.length }
    }

    @Synchronized
    override fun close() {
        closed = true
        pending.clear()
        retainedChars = 0
    }

    companion object {
        const val CHUNK_CHARS = 48 * 1024
        private const val MAX_PENDING = 4
        private const val MAX_RETAINED_CHARS = 8 * 1024 * 1024
        private val tokenPattern = Regex("[0-9a-f-]{36}")

        suspend fun receive(
            initial: String,
            read: (String, Int) -> String,
            discard: (String) -> Unit,
        ): String {
            if (initial.startsWith("I")) {
                require(initial.length in 2..CHUNK_CHARS + 1)
                return initial.substring(1)
            }
            require(initial.length <= 64)
            val parts = initial.split(':')
            require(parts.size == 3 && parts[0] == "C" && tokenPattern.matches(parts[1]))
            val token = parts[1]
            try {
                val length = parts[2].toIntOrNull() ?: error("Invalid HTTP transfer length")
                require(length in CHUNK_CHARS + 1..ProviderHttpProtocol.MAX_INVENTORY_JSON_CHARS)
                val output = StringBuilder(length)
                var count = 0
                while (output.length < length) {
                    currentCoroutineContext().ensureActive()
                    check(++count <= (length / (CHUNK_CHARS - 1)) + 2)
                    val chunk = read(token, output.length)
                    val remaining = length - output.length
                    require(chunk.length in 1..minOf(CHUNK_CHARS, remaining))
                    require(chunk.length == remaining || chunk.length >= CHUNK_CHARS - 1)
                    output.append(chunk)
                }
                currentCoroutineContext().ensureActive()
                return output.toString()
            } finally {
                runCatching { discard(token) }
            }
        }
    }
}
