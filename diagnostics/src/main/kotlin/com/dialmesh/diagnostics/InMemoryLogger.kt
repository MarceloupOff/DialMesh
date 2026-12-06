package com.dialmesh.diagnostics

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thread-safe, linearizable bounded ring-buffer logger keeping at most [maxEntries] sanitized technical log entries.
 */
class InMemoryLogger(
    val maxEntries: Int = 500,
    initialVerboseEnabled: Boolean = true,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : DialMeshLogger {

    init {
        require(maxEntries in 1..10_000) { "maxEntries must be between 1 and 10000" }
    }

    private val lock = Any()
    private var nextId: Long = 1L
    private val verboseEnabled = AtomicBoolean(initialVerboseEnabled)
    private val buffer = ArrayDeque<LogEntry>(minOf(maxEntries, 64))
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())

    override val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun setVerboseEnabled(enabled: Boolean) {
        verboseEnabled.set(enabled)
    }

    fun isVerboseEnabled(): Boolean = verboseEnabled.get()

    override fun log(level: LogLevel, tag: String, message: String, throwable: Throwable?) {
        if (level == LogLevel.VERBOSE && !verboseEnabled.get()) {
            return
        }
        val sanitizedTag = LogSanitizer.sanitizeTag(tag)
        val sanitizedMessage = LogSanitizer.sanitizeMessage(message)
        val errType = throwable?.javaClass?.simpleName

        synchronized(lock) {
            val entry = LogEntry(
                id = nextId++,
                timestampMs = clockMs(),
                level = level,
                tag = sanitizedTag,
                message = sanitizedMessage,
                errorType = errType,
            )
            if (buffer.size >= maxEntries) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            _entries.value = buffer.toList()
        }
    }

    override fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }
}
