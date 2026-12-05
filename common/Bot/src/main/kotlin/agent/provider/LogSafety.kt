package agent.provider

/** Best-effort redaction of common credentials in SDK diagnostics; never log raw config objects. */
object LogSafety {
    fun clean(text: String): String = LogSafetyEngine.clean(text)
}
