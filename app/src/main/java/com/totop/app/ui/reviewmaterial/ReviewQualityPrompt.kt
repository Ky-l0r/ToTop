package com.totop.app.ui.reviewmaterial

import android.content.Context

/** 复习资料例题质量复核提示词（外置 assets）。 */
object ReviewQualityPrompt {
    const val ASSET_PATH: String = "prompts/review_quality_check.md"

    @Volatile
    private var cached: String? = null

    fun load(context: Context): String {
        cached?.let { return it }
        val text =
            context.assets.open(ASSET_PATH).use { stream ->
                stream.reader(Charsets.UTF_8).readText()
            }
        require(text.isNotBlank()) { "质量复核提示词为空：" + ASSET_PATH }
        cached = text
        return text
    }
}
