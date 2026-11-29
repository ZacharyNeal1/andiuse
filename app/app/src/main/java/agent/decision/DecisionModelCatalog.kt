package agent.decision

enum class DecisionModelFamily {
    D1_2B,
    IVONNET_0_8B
}

enum class DecisionModelSpec(
    val id: String,
    val family: DecisionModelFamily,
    val displayName: String,
    val repoId: String,
    val quantizationLabel: String,
    val weightsFileName: String,
    val weightsUrl: String,
    val weightsSizeBytes: Long,
    val readoutFileName: String?,
    val readoutUrl: String?,
    val readoutSizeBytes: Long,
    val mmprojFileName: String?,
    val mmprojUrl: String?,
    val mmprojSizeBytes: Long,
    val estimatedRamMb: Int,
    val minTotalRamMb: Long,
    val description: String
) {
    D1_2B(
        id = "d1-2b",
        family = DecisionModelFamily.D1_2B,
        displayName = "Liquid AI d1-2B",
        repoId = "LiquidAI/d1-2B-GGUF",
        quantizationLabel = "Q4_K_M (GGUF)",
        weightsFileName = "d1-2B-Q4_K_M.gguf",
        weightsUrl = "https://huggingface.co/LiquidAI/d1-2B-GGUF/resolve/main/d1-2B-Q4_K_M.gguf",
        weightsSizeBytes = 1_250_000_000L,
        readoutFileName = null,
        readoutUrl = null,
        readoutSizeBytes = 0L,
        mmprojFileName = "mmproj-d1-2B-F16.gguf",
        mmprojUrl = "https://huggingface.co/LiquidAI/d1-2B-GGUF/resolve/main/mmproj-d1-2B-F16.gguf",
        mmprojSizeBytes = 400_000_000L,
        estimatedRamMb = 1650,
        minTotalRamMb = 4096L,
        description = "Fast calibrated decision model (choice/noul/score) via llama.cpp /v1/systemone or local logit pass."
    ),
    IVONNET_0_8B(
        id = "ivonnet-0.8b",
        family = DecisionModelFamily.IVONNET_0_8B,
        displayName = "Illuin Ivonnet-0.8B",
        repoId = "Hansda/Ivonnet-0.8B-GGUF",
        quantizationLabel = "Q4_K_M + F32 Readout (GGUF)",
        weightsFileName = "Ivonnet-0.8B-Q4_K_M.gguf",
        weightsUrl = "https://huggingface.co/Hansda/Ivonnet-0.8B-GGUF/resolve/main/Ivonnet-0.8B-Q4_K_M.gguf",
        weightsSizeBytes = 550_000_000L,
        readoutFileName = "readout-Ivonnet-0.8B-F32.gguf",
        readoutUrl = "https://huggingface.co/Hansda/Ivonnet-0.8B-GGUF/resolve/main/readout-Ivonnet-0.8B-F32.gguf",
        readoutSizeBytes = 12_000_000L,
        mmprojFileName = "mmproj-Ivonnet-0.8B-F16.gguf",
        mmprojUrl = "https://huggingface.co/Hansda/Ivonnet-0.8B-GGUF/resolve/main/mmproj-Ivonnet-0.8B-F16.gguf",
        mmprojSizeBytes = 250_000_000L,
        estimatedRamMb = 900,
        minTotalRamMb = 3072L,
        description = "Ultra-compact 0.8B decision model with dedicated F32 readout head for non-causal option scoring."
    );

    val weightsSizeMb: Int get() = ((weightsSizeBytes + 524_288L) / 1_048_576L).toInt()
    val readoutSizeMb: Int get() = ((readoutSizeBytes + 524_288L) / 1_048_576L).toInt()
    val mmprojSizeMb: Int get() = ((mmprojSizeBytes + 524_288L) / 1_048_576L).toInt()

    companion object {
        fun fromId(id: String?): DecisionModelSpec? = entries.firstOrNull { it.id == id }
    }
}
