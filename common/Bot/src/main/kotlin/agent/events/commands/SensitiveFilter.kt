package agent.events.commands

/** Direction is kept outside the detector so the same policy can be used for QQ and game traffic. */
enum class AuditDirection { QQ_TO_GAME, GAME_TO_QQ }

data class SensitiveAuditResult(
    val original: String,
    val sanitized: String,
    val matchedWords: List<String>,
    val blocked: Boolean,
    val aiBlocked: Boolean = false,
    val aiReason: String = ""
)

/**
 * Local first-pass moderation and optional AI review. The Java engine owns the algorithm;
 * this object retains Kotlin default arguments and the public INSTANCE JVM entry point.
 */
object SensitiveFilter {
    fun builtInWords(): List<String> = SensitiveFilterEngine.builtInWords()

    fun effectiveWords(words: List<String>, allowNone: Boolean = false): List<String> =
        SensitiveFilterEngine.effectiveWords(words, allowNone)

    fun inspect(
        value: String,
        words: List<String> = emptyList(),
        allowNone: Boolean = false,
        baseUrl: String? = null,
        apiKey: String? = null,
        model: String? = null,
        aiReview: Boolean = false
    ): SensitiveAuditResult = SensitiveFilterEngine.inspect(value, words, allowNone, baseUrl, apiKey, model, aiReview)

    /** Return words matched after Unicode normalization and separator removal. */
    fun findMatches(value: String, words: List<String>, allowNone: Boolean = false): List<String> =
        SensitiveFilterEngine.findMatches(value, words, allowNone)

    /** Mark literal words in Agent context with *word* while preserving the original word. */
    fun maskWrapped(value: String, matches: List<String>): String = SensitiveFilterEngine.maskWrapped(value, matches)

    fun maskForAi(value: String, words: List<String>, allowNone: Boolean = false): Pair<String, List<String>> =
        SensitiveFilterEngine.maskForAi(value, words, allowNone)

    /** Compatibility API used by existing formatting paths. */
    fun filter(
        value: String,
        baseUrl: String? = null,
        apiKey: String? = null,
        model: String? = null,
        words: List<String> = emptyList(),
        allowNone: Boolean = false,
        aiReview: Boolean = false
    ): String = SensitiveFilterEngine.filter(value, baseUrl, apiKey, model, words, allowNone, aiReview)
}
