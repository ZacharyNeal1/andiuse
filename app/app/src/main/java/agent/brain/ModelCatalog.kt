package agent.brain

enum class LfmModelSpec(
    val id: String,
    val displayName: String,
    val quantizationLabel: String,
    val fileName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val estimatedRamMb: Int,
    val minTotalRamMb: Long,
    val speedLabel: String,
    val intelligenceLabel: String,
    val supportsThinkingToggle: Boolean,
    val tradeOffSummary: String
) {
    LFM2_700M(
        id = "lfm2-700m",
        displayName = "LFM2 700M",
        quantizationLabel = "Q4_0 (GGUF)",
        fileName = "LFM2-700M-Q4_0.gguf",
        downloadUrl = "https://huggingface.co/LiquidAI/LFM2-700M-GGUF/resolve/main/LFM2-700M-Q4_0.gguf",
        sizeBytes = 446_321_600L,
        estimatedRamMb = 650,
        minTotalRamMb = 3072L,
        speedLabel = "Fastest",
        intelligenceLabel = "Lightweight (weaker reasoning)",
        supportsThinkingToggle = false,
        tradeOffSummary = "Smallest (~426 MB storage, ~650 MB RAM). Fastest on entry-level phones, but weaker on multi-step reasoning."
    ),
    LFM25_1_2B_INSTRUCT(
        id = "lfm2.5-1.2b-instruct",
        displayName = "LFM2.5 1.2B Instruct",
        quantizationLabel = "Official QAD Q4_0 (GGUF)",
        fileName = "LFM2.5-1.2B-Instruct-QAD-Q4_0.gguf",
        downloadUrl = "https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/resolve/main/LFM2.5-1.2B-Instruct-QAD-Q4_0.gguf",
        sizeBytes = 695_755_488L,
        estimatedRamMb = 950,
        minTotalRamMb = 4096L,
        speedLabel = "Balanced",
        intelligenceLabel = "Balanced reasoning & instruction following",
        supportsThinkingToggle = false,
        tradeOffSummary = "Official QAD Q4 (~664 MB storage, ~950 MB RAM). Best all-around balance of speed and reliability."
    ),
    LFM3_1_7B(
        id = "lfm3-1.7b",
        displayName = "LFM3 1.7B",
        quantizationLabel = "Official QAD Q4_0 (GGUF)",
        fileName = "LFM3-1.7B-QAD-Q4_0.gguf",
        downloadUrl = "https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/resolve/main/LFM3-1.7B-QAD-Q4_0.gguf",
        sizeBytes = 1_049_615_680L,
        estimatedRamMb = 1450,
        minTotalRamMb = 6144L,
        speedLabel = "Slower on mid-range CPUs",
        intelligenceLabel = "Highest intelligence (selective thinking)",
        supportsThinkingToggle = true,
        tradeOffSummary = "Official QAD Q4 (~1.0 GB storage, ~1.45 GB RAM). Note: requires llama.cpp v0.8.0+ (unsupported by current bundled Llamatik 1.10.1 runtime)."
    ),
    MINICPM5_2B(
        id = "minicpm5-2b",
        displayName = "MiniCPM5 2B",
        quantizationLabel = "Q4_K_M (GGUF)",
        fileName = "MiniCPM5-2B-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/openbmb/MiniCPM5-2B-GGUF/resolve/main/MiniCPM5-2B-Q4_K_M.gguf",
        sizeBytes = 1_561_318_368L,
        estimatedRamMb = 2100,
        minTotalRamMb = 6144L,
        speedLabel = "Balanced (2B class)",
        intelligenceLabel = "Top 2B-class tool & multi-step agent model",
        supportsThinkingToggle = true,
        tradeOffSummary = "Q4_K_M (~1.49 GB storage, ~2.1 GB RAM). Strong tool/API orchestration; supports selective thinking."
    ),
    QWEN35_2B(
        id = "qwen3.5-2b",
        displayName = "Qwen3.5 2B",
        quantizationLabel = "Q4_K_M (GGUF)",
        fileName = "Qwen3.5-2B-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf",
        sizeBytes = 1_280_835_840L,
        estimatedRamMb = 1750,
        minTotalRamMb = 6144L,
        speedLabel = "Moderate",
        intelligenceLabel = "Compact multi-step reasoning (thinking capped/disabled)",
        supportsThinkingToggle = true,
        tradeOffSummary = "Q4_K_M (~1.22 GB storage, ~1.75 GB RAM). Lighter alternative to 4B; keep thinking disabled for responsiveness."
    ),
    QWEN35_4B(
        id = "qwen3.5-4b",
        displayName = "Qwen3.5 4B",
        quantizationLabel = "Q4_K_M (GGUF)",
        fileName = "Qwen3.5-4B-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_K_M.gguf",
        sizeBytes = 2_740_937_888L,
        estimatedRamMb = 3400,
        minTotalRamMb = 8192L,
        speedLabel = "Heavy on phones",
        intelligenceLabel = "High-capability multi-step agent reasoning",
        supportsThinkingToggle = true,
        tradeOffSummary = "Q4_K_M (~2.61 GB storage, ~3.4 GB RAM). Strong jump in multi-step accuracy; heavy on mobile RAM/CPU."
    ),
    GRANITE_4_2_3B(
        id = "granite-4.2-3b",
        displayName = "Granite 4.2 3B",
        quantizationLabel = "Q4_K_M (GGUF)",
        fileName = "granite-4.2-3b-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/ibm-granite/granite-4.2-3b-GGUF/resolve/main/granite-4.2-3b-Q4_K_M.gguf",
        sizeBytes = 2_244_011_552L,
        estimatedRamMb = 2850,
        minTotalRamMb = 8192L,
        speedLabel = "Heavy on phones",
        intelligenceLabel = "Strong tool calling & enterprise reasoning",
        supportsThinkingToggle = true,
        tradeOffSummary = "Q4_K_M (~2.14 GB storage, ~2.85 GB RAM). Thinking kept off by default to avoid latency spikes."
    ),
    HAMMER_2_1_1_5B(
        id = "hammer-2.1-1.5b",
        displayName = "Hammer 2.1 1.5B",
        quantizationLabel = "Q4_K_M (GGUF)",
        fileName = "Hammer2.1-1.5b.Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/mradermacher/Hammer2.1-1.5b-GGUF/resolve/main/Hammer2.1-1.5b.Q4_K_M.gguf",
        sizeBytes = 985_701_504L,
        estimatedRamMb = 1350,
        minTotalRamMb = 4096L,
        speedLabel = "Fast",
        intelligenceLabel = "Purpose-built for multi-turn function calling",
        supportsThinkingToggle = false,
        tradeOffSummary = "Q4_K_M (~940 MB storage, ~1.35 GB RAM). Fast function calling; weaker at complex branching logic than 2B–4B models."
    ),
    XLAM_2_1B_FC_R(
        id = "xlam-2-1b-fc-r",
        displayName = "xLAM 2 1B fc-r",
        quantizationLabel = "Q4_K_M (GGUF)",
        fileName = "xLAM-2-1B-fc-r-Q4_K_M.gguf",
        downloadUrl = "https://huggingface.co/Salesforce/xLAM-2-1b-fc-r-gguf/resolve/main/xLAM-2-1B-fc-r-Q4_K_M.gguf",
        sizeBytes = 986_048_192L,
        estimatedRamMb = 1350,
        minTotalRamMb = 4096L,
        speedLabel = "Fast",
        intelligenceLabel = "Purpose-built for multi-turn function calling",
        supportsThinkingToggle = false,
        tradeOffSummary = "Q4_K_M (~940 MB storage, ~1.35 GB RAM). Compact tool-calling model; faster weights, lighter branching reasoning."
    );

    val sizeMb: Int get() = ((sizeBytes + 524_288L) / 1_048_576L).toInt()

    companion object {
        fun fromId(id: String?): LfmModelSpec? = entries.firstOrNull { it.id == id }
    }
}

object ModelCatalog {
    val lfmModels: List<LfmModelSpec> = LfmModelSpec.entries
}
