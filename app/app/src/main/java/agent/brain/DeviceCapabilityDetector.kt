package agent.brain

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import java.io.File

data class DeviceCapabilities(
    val totalRamMb: Long,
    val availableRamMb: Long,
    val availableStorageMb: Long,
    val cpuCores: Int,
    val isArm64: Boolean
)

data class ModelRecommendation(
    val recommended: LfmModelSpec,
    val reason: String,
    val verifiedByBenchmark: Boolean
)

object DeviceCapabilityDetector {

    private const val MIN_ACCEPTABLE_TPS = 4.0

    fun detect(context: Context): DeviceCapabilities {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)

        val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(0L)
        val availRamMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L)

        val storageDir: File = context.filesDir
        val stat = StatFs(storageDir.absolutePath)
        val availStorageMb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024L * 1024L)

        val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val isArm64 = Build.SUPPORTED_ABIS.any { it.contains("arm64", ignoreCase = true) }

        return DeviceCapabilities(
            totalRamMb = totalRamMb,
            availableRamMb = availRamMb,
            availableStorageMb = availStorageMb,
            cpuCores = cpuCores,
            isArm64 = isArm64
        )
    }

    fun recommend(
        capabilities: DeviceCapabilities,
        benchmarks: Map<LfmModelSpec, LocalBenchmarkResult> = emptyMap()
    ): ModelRecommendation {
        // 1. Hardware baseline candidate
        // Note: LFM3 1.7B is excluded from auto-recommendation until bundled llama.cpp supports the lfm3 GGUF architecture.
        val hwCandidate = when {
            !capabilities.isArm64 || capabilities.totalRamMb < 3584L || capabilities.availableStorageMb < 900L -> {
                LfmModelSpec.LFM2_700M
            }
            capabilities.totalRamMb >= 4000L && capabilities.availableStorageMb >= 900L -> {
                LfmModelSpec.LFM25_1_2B_INSTRUCT
            }
            else -> LfmModelSpec.LFM2_700M
        }

        // 2. Refine using verified local benchmark results when available
        val candidateBench = benchmarks[hwCandidate]
        if (candidateBench != null) {
            if (candidateBench.success && candidateBench.lfmTokensPerSec >= MIN_ACCEPTABLE_TPS) {
                return ModelRecommendation(
                    recommended = hwCandidate,
                    reason = "Verified by local benchmark (${"%.1f".format(candidateBench.lfmTokensPerSec)} tok/s, ${capabilities.totalRamMb} MB RAM).",
                    verifiedByBenchmark = true
                )
            }
            // If the hardware candidate failed or was too slow in local benchmarking, step down to the best passing tier
            val fallbackOrder = listOf(
                LfmModelSpec.LFM3_1_7B,
                LfmModelSpec.LFM25_1_2B_INSTRUCT,
                LfmModelSpec.LFM2_700M
            ).filter { it.ordinal > -1 }

            val passingVerified = fallbackOrder.firstOrNull { spec ->
                val b = benchmarks[spec]
                b != null && b.success && b.lfmTokensPerSec >= MIN_ACCEPTABLE_TPS
            }
            if (passingVerified != null) {
                val b = benchmarks[passingVerified]!!
                return ModelRecommendation(
                    recommended = passingVerified,
                    reason = "Downgraded from ${hwCandidate.displayName} after local benchmark; ${passingVerified.displayName} verified at ${"%.1f".format(b.lfmTokensPerSec)} tok/s.",
                    verifiedByBenchmark = true
                )
            }

            // Step down one tier if hardware candidate failed benchmark and lower tier hasn't been benchmarked yet
            val steppedDown = when (hwCandidate) {
                LfmModelSpec.LFM3_1_7B -> LfmModelSpec.LFM25_1_2B_INSTRUCT
                LfmModelSpec.LFM25_1_2B_INSTRUCT -> LfmModelSpec.LFM2_700M
                LfmModelSpec.LFM2_700M -> LfmModelSpec.LFM2_700M
                else -> LfmModelSpec.LFM2_700M
            }
            return ModelRecommendation(
                recommended = steppedDown,
                reason = "Stepped down from ${hwCandidate.displayName} after local benchmark (${"%.1f".format(candidateBench.lfmTokensPerSec)} tok/s).",
                verifiedByBenchmark = true
            )
        }

        val hwReason = when (hwCandidate) {
            LfmModelSpec.LFM3_1_7B ->
                "Recommended for ${capabilities.totalRamMb} MB RAM, ${capabilities.cpuCores} CPU cores, and ${capabilities.availableStorageMb} MB free storage. Run a local benchmark to verify speed."
            LfmModelSpec.LFM25_1_2B_INSTRUCT ->
                "Balanced choice for ${capabilities.totalRamMb} MB RAM and ${capabilities.availableStorageMb} MB free storage. Run a local benchmark to verify speed."
            LfmModelSpec.LFM2_700M ->
                "Lightweight choice for ${capabilities.totalRamMb} MB RAM / ${capabilities.availableStorageMb} MB free storage."
            else ->
                "Selected for ${capabilities.totalRamMb} MB RAM and ${capabilities.availableStorageMb} MB free storage. Run a local benchmark to verify speed."
        }
        return ModelRecommendation(
            recommended = hwCandidate,
            reason = hwReason,
            verifiedByBenchmark = false
        )
    }
}
