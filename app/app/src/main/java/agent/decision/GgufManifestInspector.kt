package agent.decision

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Lightweight GGUF binary header/manifest inspector used to validate model & readout
 * files (e.g. `readout-Ivonnet-0.8B-F32.gguf`) without loading the full tensor graph.
 */
data class GgufManifestInfo(
    val validMagic: Boolean,
    val version: Int,
    val tensorCount: Long,
    val metadataKvCount: Long,
    val fileSizeBytes: Long,
    val diagnostic: String
)

object GgufManifestInspector {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian

    fun inspect(file: File): GgufManifestInfo {
        if (!file.exists()) {
            return GgufManifestInfo(false, 0, 0L, 0L, 0L, "File not found: ${file.name}")
        }
        val size = file.length()
        if (size < 24L) {
            return GgufManifestInfo(false, 0, 0L, 0L, size, "File too small ($size bytes) to be a valid GGUF")
        }
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(24)
                raf.readFully(header)
                val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val magic = buf.int
                val version = buf.int
                val tensorCount = buf.long
                val kvCount = buf.long
                val valid = magic == GGUF_MAGIC && version in 1..4
                val diag = if (valid) {
                    "GGUF v$version (${file.name}): $tensorCount tensors, $kvCount metadata keys"
                } else {
                    "Invalid GGUF header in ${file.name}: magic=0x${magic.toString(16)}, version=$version"
                }
                GgufManifestInfo(valid, version, tensorCount, kvCount, size, diag)
            }
        } catch (e: Exception) {
            GgufManifestInfo(false, 0, 0L, 0L, size, "Failed to read GGUF header: ${e.message}")
        }
    }
}
