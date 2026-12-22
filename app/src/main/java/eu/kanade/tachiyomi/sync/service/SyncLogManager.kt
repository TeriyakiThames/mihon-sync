package eu.kanade.tachiyomi.sync.service

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Serializable
data class SyncLogEntry(
    val timestamp: Long,
    val operation: String,
    val status: String,
    val durationMs: Long,
    val message: String,
    val errorDetails: String? = null,
)

/**
 * Records recent sync attempts (from the last 24 hours) for inspection in Debug Info
 * and export as a plain-text log file.
 *
 * Never stores secrets such as encryption keys.
 */
@SingleIn(AppScope::class)
class SyncLogManager private constructor(
    private val logFile: File?,
    private val clock: () -> Long,
) {
    @Inject
    constructor(context: Context) : this(
        logFile = File(context.filesDir, LOG_FILE_NAME),
        clock = System::currentTimeMillis,
    )

    companion object {
        const val LOG_FILE_NAME = "sync_logs.json"
        const val RETENTION_MILLIS = 24L * 60L * 60L * 1000L
        const val MAX_ENTRIES = 200

        private val TIMESTAMP_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

        fun forTesting(logFile: File?, clock: () -> Long = System::currentTimeMillis): SyncLogManager {
            return SyncLogManager(logFile = logFile, clock = clock)
        }
    }

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _logs = MutableStateFlow<List<SyncLogEntry>>(emptyList())
    val logs: StateFlow<List<SyncLogEntry>> = _logs.asStateFlow()

    init {
        synchronized(lock) {
            val loaded = loadFromDiskLocked()
            val pruned = pruneOldLocked(loaded)
            _logs.value = pruned
            if (pruned.size != loaded.size) {
                saveToDiskLocked(pruned)
            }
        }
    }

    fun record(
        operation: String,
        status: String,
        durationMs: Long,
        message: String,
        errorDetails: String? = null,
    ) {
        val now = clock()
        val entry = SyncLogEntry(
            timestamp = now,
            operation = operation,
            status = status,
            durationMs = durationMs.coerceAtLeast(0L),
            message = message,
            errorDetails = errorDetails?.take(MAX_ERROR_LENGTH),
        )

        synchronized(lock) {
            val updated = pruneOldLocked(listOf(entry) + _logs.value)
                .take(MAX_ENTRIES)
            _logs.value = updated
            saveToDiskLocked(updated)
        }
    }

    fun getLogs(): List<SyncLogEntry> {
        synchronized(lock) {
            val pruned = pruneOldLocked(_logs.value)
            if (pruned.size != _logs.value.size) {
                _logs.value = pruned
                saveToDiskLocked(pruned)
            }
            return pruned
        }
    }

    fun clearLogs() {
        synchronized(lock) {
            _logs.value = emptyList()
            try {
                if (logFile?.exists() == true) {
                    logFile.delete()
                }
            } catch (_: Exception) {
                // Ignore deletion failure
            }
        }
    }

    fun exportAsText(zoneId: ZoneId = ZoneId.systemDefault()): String {
        val entries = getLogs()
        val nowStr = formatTimestamp(clock(), zoneId)
        return buildString {
            appendLine("Mihon Sync Log (last 24 hours)")
            appendLine("Exported: $nowStr")
            appendLine("Entries: ${entries.size}")
            appendLine("=".repeat(60))
            if (entries.isEmpty()) {
                appendLine("No sync attempts recorded in the last 24 hours.")
            } else {
                entries.forEach { entry ->
                    appendLine(formatEntry(entry, zoneId))
                    appendLine("-".repeat(60))
                }
            }
        }
    }

    fun formatEntry(entry: SyncLogEntry, zoneId: ZoneId = ZoneId.systemDefault()): String = buildString {
        append("[")
        append(formatTimestamp(entry.timestamp, zoneId))
        append("] ")
        append(entry.operation)
        append(" | ")
        append(entry.status)
        append(" | ")
        append(entry.durationMs)
        appendLine("ms")
        append("  ")
        appendLine(entry.message)
        if (!entry.errorDetails.isNullOrBlank()) {
            entry.errorDetails.lineSequence().forEach { line ->
                append("  ")
                appendLine(line)
            }
        }
    }.trimEnd()

    private fun formatTimestamp(epochMillis: Long, zoneId: ZoneId): String {
        return Instant.ofEpochMilli(epochMillis)
            .atZone(zoneId)
            .format(TIMESTAMP_FORMATTER)
    }

    private fun pruneOldLocked(entries: List<SyncLogEntry>): List<SyncLogEntry> {
        val cutoff = clock() - RETENTION_MILLIS
        return entries
            .filter { it.timestamp >= cutoff }
            .sortedByDescending { it.timestamp }
    }

    private fun loadFromDiskLocked(): List<SyncLogEntry> {
        val file = logFile ?: return emptyList()
        if (!file.exists()) return emptyList()
        return try {
            val content = file.readText(Charsets.UTF_8)
            if (content.isBlank()) {
                emptyList()
            } else {
                json.decodeFromString<List<SyncLogEntry>>(content)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveToDiskLocked(entries: List<SyncLogEntry>) {
        val file = logFile ?: return
        try {
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(entries), Charsets.UTF_8)
        } catch (_: Exception) {
            // Avoid failing sync operations due to log persistence errors
        }
    }
}

private const val MAX_ERROR_LENGTH = 2000
