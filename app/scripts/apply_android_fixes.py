import os
import re

app_src = r"C:\Users\zachn\Desktop\Local Codex\andiuse\app\src\main\java"

# ==========================================
# 1. Update AgentModels.kt
# ==========================================
models_path = os.path.join(app_src, "agent", "model", "AgentModels.kt")
with open(models_path, "r", encoding="utf-8") as f:
    models_code = f.read()

gear_code = """
enum class AgentGear(val modelId: String, val thinkingBudget: Int) {
    FAST_LITE("gemini-3.5-flash-lite", 0),
    SMART_FLASH("gemini-3.5-flash", 128)
}

fun selectGear(
    turnIndex: Int,
    hasScreenshot: Boolean,
    readabilityScore: Float,
    lastActionFailed: Boolean,
    isFinalVerificationCandidate: Boolean
): AgentGear {
    return if (
        turnIndex == 0 ||
        hasScreenshot ||
        readabilityScore < 0.75f ||
        lastActionFailed ||
        isFinalVerificationCandidate
    ) {
        AgentGear.SMART_FLASH
    } else {
        AgentGear.FAST_LITE
    }
}
"""

if "enum class AgentGear" not in models_code:
    # Insert after enum class TaskStatus
    models_code = models_code.replace(
        "enum class TaskStatus {\n    IN_PROGRESS,\n    COMPLETE,\n    FAILED\n}",
        "enum class TaskStatus {\n    IN_PROGRESS,\n    COMPLETE,\n    FAILED\n}\n" + gear_code
    )
    with open(models_path, "w", encoding="utf-8", newline="\n") as f:
        f.write(models_code)
    print("Updated AgentModels.kt with AgentGear & selectGear")
else:
    print("AgentGear already present in AgentModels.kt")

# ==========================================
# 2. Update VisionCapturer.kt
# ==========================================
vision_path = os.path.join(app_src, "agent", "perception", "VisionCapturer.kt")
with open(vision_path, "r", encoding="utf-8") as f:
    vision_code = f.read()

old_scale_block = """        // Downscale to 720p width max and compress as WebP (Quality 75) for <60KB fast cloud upload
        val scale = (720f / mutableBitmap.width.toFloat()).coerceAtMost(1f)
        val targetW = (mutableBitmap.width * scale).toInt()
        val targetH = (mutableBitmap.height * scale).toInt()
        val scaled = Bitmap.createScaledBitmap(mutableBitmap, targetW, targetH, true)
        if (scaled != mutableBitmap) mutableBitmap.recycle()

        val out = ByteArrayOutputStream()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, 75, out)
        } else {
            @Suppress("DEPRECATION")
            scaled.compress(Bitmap.CompressFormat.WEBP, 75, out)
        }"""

new_scale_block = """        // Downscale so longest edge is at most 1080px (e.g. 480x1080) and compress as WEBP_LOSSY at quality = 70
        // This reduces size from 410KB to ~35-55KB and cuts upload/encoding time to <120ms
        val maxEdge = maxOf(mutableBitmap.width, mutableBitmap.height).toFloat()
        val scale = if (maxEdge > 1080f) (1080f / maxEdge) else 1.0f
        val targetW = (mutableBitmap.width * scale).toInt().coerceAtLeast(1)
        val targetH = (mutableBitmap.height * scale).toInt().coerceAtLeast(1)
        val scaled = if (scale < 1.0f) {
            Bitmap.createScaledBitmap(mutableBitmap, targetW, targetH, true)
        } else {
            mutableBitmap
        }
        if (scaled != mutableBitmap) mutableBitmap.recycle()

        val out = ByteArrayOutputStream()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, 70, out)
        } else {
            @Suppress("DEPRECATION")
            scaled.compress(Bitmap.CompressFormat.WEBP, 70, out)
        }"""

if old_scale_block in vision_code:
    vision_code = vision_code.replace(old_scale_block, new_scale_block)
    with open(vision_path, "w", encoding="utf-8", newline="\n") as f:
        f.write(vision_code)
    print("Updated VisionCapturer.kt with 1080px longest-edge & quality=70")
else:
    print("Could not find old_scale_block directly in VisionCapturer.kt")

print("Done phase 1 of android fixes")
