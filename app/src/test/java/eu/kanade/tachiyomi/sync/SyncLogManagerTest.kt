package eu.kanade.tachiyomi.sync

import eu.kanade.tachiyomi.sync.service.SyncLogManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.ZoneOffset

class SyncLogManagerTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `records entries and prunes entries older than 24 hours`() {
        var now = 1_700_000_000_000L
        val logFile = File(tempDir, "sync_logs.json")
        val manager = SyncLogManager.forTesting(logFile = logFile, clock = { now })

        manager.record("PULL", "SUCCESS", 120L, "Pulled 1 page(s)")
        now += SyncLogManager.RETENTION_MILLIS + 1000L
        manager.record("PUSH", "FAILED", 450L, "SocketTimeoutException: timeout", "Error: timeout")

        val logs = manager.getLogs()
        assertEquals(1, logs.size)
        assertEquals("PUSH", logs[0].operation)
        assertEquals("FAILED", logs[0].status)
        assertEquals("SocketTimeoutException: timeout", logs[0].message)
    }

    @Test
    fun `persists logs to disk and reloads them`() {
        val now = 1_700_000_000_000L
        val logFile = File(tempDir, "sync_logs.json")
        val writer = SyncLogManager.forTesting(logFile = logFile, clock = { now })
        writer.record("SYNC", "SUCCESS", 300L, "Pulled 1 page(s); No local changes to push")

        val reader = SyncLogManager.forTesting(logFile = logFile, clock = { now + 5000L })
        val loaded = reader.getLogs()
        assertEquals(1, loaded.size)
        assertEquals("SYNC", loaded[0].operation)
        assertEquals(300L, loaded[0].durationMs)
    }

    @Test
    fun `exportAsText includes header, entries, and error details`() {
        val now = 1_700_000_000_000L
        val logFile = File(tempDir, "sync_logs.json")
        val manager = SyncLogManager.forTesting(logFile = logFile, clock = { now })

        manager.record(
            operation = "SYNC",
            status = "FAILED",
            durationMs = 250L,
            message = "IllegalStateException: Bad payload",
            errorDetails = "Error: java.lang.IllegalStateException: Bad payload",
        )

        val exported = manager.exportAsText(ZoneOffset.UTC)
        assertTrue(exported.contains("Mihon Sync Log (last 24 hours)"))
        assertTrue(exported.contains("Entries: 1"))
        assertTrue(exported.contains("SYNC | FAILED | 250ms"))
        assertTrue(exported.contains("IllegalStateException: Bad payload"))
    }

    @Test
    fun `clearLogs removes entries and deletes log file`() {
        val now = 1_700_000_000_000L
        val logFile = File(tempDir, "sync_logs.json")
        val manager = SyncLogManager.forTesting(logFile = logFile, clock = { now })
        manager.record("PULL", "SUCCESS", 10L, "ok")
        assertTrue(logFile.exists())

        manager.clearLogs()
        assertEquals(0, manager.getLogs().size)
        assertTrue(!logFile.exists())
    }
}
