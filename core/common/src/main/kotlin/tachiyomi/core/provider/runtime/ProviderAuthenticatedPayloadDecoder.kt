package tachiyomi.core.provider.runtime

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Internal decoder for already authorized, authenticated binary payloads.
 * No signing, key discovery, network requests or script capability grants.
 */
internal class ProviderAuthenticatedPayloadDecoder(
    private val owner: ProviderResourceOwner,
    private val resources: ProviderResourceStore,
    private val maxInputBytes: Int = 1024 * 1024,
    private val maxOutputBytes: Int = 2 * 1024 * 1024,
) {
    init {
        require(maxInputBytes >= NONCE_BYTES + TAG_BYTES)
        require(maxOutputBytes > 0)
    }

    // Frame: 12-byte nonce followed by AES-GCM ciphertext and 128-bit authentication tag.
    // Authenticate the complete frame before inflating or exposing any plaintext.
    fun decodeDeflatedUtf8(handle: ProviderResourceHandle, key: ByteArray): String {
        if (key.size !in setOf(16, 24, 32)) {
            throw ProviderHostServiceException("Provider authenticated payload key length is invalid")
        }
        val frame = resources.read(owner, handle, ProviderResourceKind.BINARY)
        if (frame.size !in (NONCE_BYTES + TAG_BYTES)..maxInputBytes) {
            throw ProviderHostServiceException("Provider authenticated payload size is invalid")
        }
        val compressed = try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(key, "AES"),
                    GCMParameterSpec(TAG_BYTES * 8, frame.copyOfRange(0, NONCE_BYTES)),
                )
                doFinal(frame, NONCE_BYTES, frame.size - NONCE_BYTES)
            }
        } catch (_: Exception) {
            throw ProviderHostServiceException("Provider authenticated payload verification failed")
        }
        try {
            return inflateBounded(compressed).decodeToString(throwOnInvalidSequence = true)
        } catch (error: ProviderHostServiceException) {
            throw error
        } catch (_: Exception) {
            throw ProviderHostServiceException("Provider authenticated payload content is invalid")
        }
    }

    private fun inflateBounded(compressed: ByteArray): ByteArray {
        val inflater = Inflater(true)
        try {
            inflater.setInput(compressed)
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > maxOutputBytes - output.size()) {
                    throw ProviderHostServiceException("Provider authenticated payload exceeds the byte limit")
                }
                if (count == 0 && !inflater.finished()) {
                    throw ProviderHostServiceException("Provider authenticated payload compression is incomplete")
                }
                output.write(buffer, 0, count)
            }
            if (inflater.remaining != 0) {
                throw ProviderHostServiceException("Provider authenticated payload compression has trailing data")
            }
            return output.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private companion object {
        const val NONCE_BYTES = 12
        const val TAG_BYTES = 16
    }
}
