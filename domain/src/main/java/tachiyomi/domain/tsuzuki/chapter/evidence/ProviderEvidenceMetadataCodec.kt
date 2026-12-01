package tachiyomi.domain.tsuzuki.chapter.evidence

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Optional, untrusted Provider release attributes and a separate local
 * work attestation. Neither grants editorial authority or Reader access.
 */
data class ProviderEvidenceMetadata(
    val language: String? = null,
    val scanlationGroup: String? = null,
    val releaseDateMillis: Long? = null,
    /** Local Host attestation, never populated from script output or portable backup. */
    val catalogWorkFingerprint: String? = null,
    /** A negative delivery observation, independent of chapter identity. */
    val externalDeliveryOnly: Boolean = false,
) {
    init {
        require(language == null || (language.isNotBlank() && language.length <= 32)) {
            "Invalid Provider observation language"
        }
        require(scanlationGroup == null || scanlationGroup.length <= 4096) {
            "Invalid Provider scanlation group"
        }
        require(releaseDateMillis == null || releaseDateMillis >= 0L) {
            "Invalid Provider release timestamp"
        }
        if (catalogWorkFingerprint != null) {
            require(CATALOG_WORK_FINGERPRINT.matches(catalogWorkFingerprint)) {
                "Invalid local catalog work attestation"
            }
        }
    }

    val hasValues: Boolean
        get() = language != null || scanlationGroup != null ||
            releaseDateMillis != null || catalogWorkFingerprint != null || externalDeliveryOnly

    private companion object {
        val CATALOG_WORK_FINGERPRINT = Regex("catalog-work-v1:[0-9a-f]{64}")
    }
}

/**
 * Versioned, bounded bytes stored *only* for recognized Provider observations.
 * An unknown BLOB is always opaque: never decoded, modified, or exported.
 * The portable backup explicitly carries only the three release fields, not
 * this BLOB or any local work attestation. V1 and V2 bytes are unchanged.
 * V3 is reserved for negative external delivery evidence, with an optional local proof.
 */
object ProviderEvidenceMetadataCodec {
    private val signature = "TSUZUKI:PROVIDER:OBS:".encodeToByteArray()
    private const val RELEASE_VERSION = 1
    private const val LOCAL_ATTESTATION_VERSION = 2
    private const val EXTERNAL_DELIVERY_VERSION = 3
    private const val MAX_BYTES = 16_384

    fun encode(value: ProviderEvidenceMetadata): ByteArray {
        if (!value.hasValues) return byteArrayOf()
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use { writer ->
            writer.write(signature)
            val version = when {
                value.externalDeliveryOnly -> EXTERNAL_DELIVERY_VERSION
                value.catalogWorkFingerprint != null -> LOCAL_ATTESTATION_VERSION
                else -> RELEASE_VERSION
            }
            writer.writeByte(version)
            writer.writeBoolean(value.language != null)
            value.language?.let(writer::writeUTF)
            writer.writeBoolean(value.scanlationGroup != null)
            value.scanlationGroup?.let(writer::writeUTF)
            writer.writeBoolean(value.releaseDateMillis != null)
            value.releaseDateMillis?.let(writer::writeLong)
            if (version == EXTERNAL_DELIVERY_VERSION) writer.writeBoolean(value.catalogWorkFingerprint != null)
            value.catalogWorkFingerprint?.let(writer::writeUTF)
        }
        return output.toByteArray().also {
            require(it.size <= MAX_BYTES) { "Provider metadata envelope exceeded byte budget" }
        }
    }

    fun decode(raw: ByteArray): ProviderEvidenceMetadata? {
        if (raw.size <= signature.size + 1 || raw.size > MAX_BYTES) return null
        if (!raw.copyOfRange(0, signature.size).contentEquals(signature)) return null
        return runCatching {
            DataInputStream(ByteArrayInputStream(raw)).use { reader ->
                val prefix = ByteArray(signature.size)
                reader.readFully(prefix)
                val version = reader.readUnsignedByte()
                require(version in RELEASE_VERSION..EXTERNAL_DELIVERY_VERSION) {
                    "Unsupported Provider metadata version"
                }
                val language = if (reader.readBoolean()) reader.readUTF() else null
                val group = if (reader.readBoolean()) reader.readUTF() else null
                val date = if (reader.readBoolean()) reader.readLong() else null
                val proof = when (version) {
                    LOCAL_ATTESTATION_VERSION -> reader.readUTF()
                    EXTERNAL_DELIVERY_VERSION -> if (reader.readBoolean()) reader.readUTF() else null
                    else -> null
                }
                require(reader.available() == 0) { "Unexpected Provider metadata trailing bytes" }
                ProviderEvidenceMetadata(language, group, date, proof, version == EXTERNAL_DELIVERY_VERSION)
                    .takeIf { it.hasValues && encode(it).contentEquals(raw) }
            }
        }.getOrNull()
    }

    fun isPortable(raw: ByteArray): Boolean = raw.isEmpty() || decode(raw) != null
}
