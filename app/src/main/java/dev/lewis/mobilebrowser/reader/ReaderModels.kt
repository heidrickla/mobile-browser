package dev.lewis.mobilebrowser.reader

import org.json.JSONObject

/**
 * Which link in the extraction chain produced the article. Surfaced in the UI so
 * a bad render is diagnosable without attaching a debugger.
 */
enum class ExtractionSource {
    /** schema.org NewsArticle/Article `articleBody` from a ld+json block. */
    JSON_LD,

    /** A framework hydration payload (`__NEXT_DATA__`, `__NUXT__`, Apollo cache). */
    HYDRATION,

    /** Mozilla Readability, if vendored. */
    READABILITY,

    /** Built-in text-density fallback. */
    HEURISTIC,
    ;

    companion object {
        fun parse(raw: String?): ExtractionSource =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: HEURISTIC
    }
}

data class ReaderArticle(
    val title: String,
    val byline: String?,
    val siteName: String?,
    val publishedTime: String?,
    val contentHtml: String,
    val textLength: Int,
    val source: ExtractionSource,
) {
    companion object {
        fun fromJson(json: JSONObject): ReaderArticle? {
            val content = json.optString("contentHtml").takeIf { it.isNotBlank() } ?: return null
            return ReaderArticle(
                title = json.optString("title").ifBlank { "Untitled" },
                byline = json.optString("byline").takeIf { it.isNotBlank() },
                siteName = json.optString("siteName").takeIf { it.isNotBlank() },
                publishedTime = json.optString("publishedTime").takeIf { it.isNotBlank() },
                contentHtml = content,
                textLength = json.optInt("textLength"),
                source = ExtractionSource.parse(json.optString("source")),
            )
        }
    }
}

/**
 * Reader availability for the current page.
 *
 * The content script probes on load and reports [Available]; the user taps to
 * reach [Active]. Auto-detect, manual activation — nothing is hijacked.
 */
sealed interface ReaderState {
    /** Page isn't article-shaped, or hasn't been probed yet. */
    data object Unavailable : ReaderState

    /** Extraction looks likely to succeed. Show the reader affordance. */
    data class Available(val estimatedLength: Int) : ReaderState

    /** Reader view is showing [article]; [sourceUrl] is what to return to. */
    data class Active(val article: ReaderArticle, val sourceUrl: String) : ReaderState

    /**
     * The publisher declared this page subscriber-only via schema.org
     * `isAccessibleForFree: false` and shipped no article body.
     *
     * Distinct from [Failed] because it is not a bug and not retryable: the text
     * is not on the device. The UI says so plainly rather than leaving the user
     * to wonder whether extraction broke.
     */
    data class ServerGated(val publisher: String, val message: String) : ReaderState

    /** The user asked for reader mode and extraction came up empty. */
    data class Failed(val reason: String) : ReaderState
}
