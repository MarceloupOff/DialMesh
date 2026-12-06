package com.dialmesh.diagnostics

enum class LogLevel(val priority: Int) {
    VERBOSE(0),
    DEBUG(1),
    INFO(2),
    WARN(3),
    ERROR(4),
}

data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val errorType: String? = null,
)

interface DialMeshLogger {
    val entries: kotlinx.coroutines.flow.StateFlow<List<LogEntry>>

    fun log(level: LogLevel, tag: String, message: String, throwable: Throwable? = null)

    fun v(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.VERBOSE, tag, message, throwable)

    fun d(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.DEBUG, tag, message, throwable)

    fun i(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.INFO, tag, message, throwable)

    fun w(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.WARN, tag, message, throwable)

    fun e(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.ERROR, tag, message, throwable)

    fun clear()
}

object NoOpLogger : DialMeshLogger {
    override val entries: kotlinx.coroutines.flow.StateFlow<List<LogEntry>> =
        kotlinx.coroutines.flow.MutableStateFlow(emptyList())

    override fun log(level: LogLevel, tag: String, message: String, throwable: Throwable?) = Unit

    override fun clear() = Unit
}
