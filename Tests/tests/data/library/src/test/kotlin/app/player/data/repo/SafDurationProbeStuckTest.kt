package app.player.data.repo

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.player.core.database.AppDatabase
import app.player.core.database.MediaEntity
import app.player.core.database.SafProbeRow
import app.player.core.log.NoopAppLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Bug 6 (probe timeout): withTimeoutOrNull cannot interrupt a blocking
 * MediaMetadataRetriever.setDataSource(), so a hung provider blocked the probe
 * batch forever while probeBatchLock was held. The fix runs the probe in a job
 * that is not a child of the caller and applies the timeout to the await only;
 * stuck probes are capped and further probing is skipped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SafDurationProbeStuckTest {

    private lateinit var db: AppDatabase
    private lateinit var sources: HangingSources

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        sources = HangingSources()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun probe() = SafDurationProbe(
        mediaDao = db.mediaDao(),
        sources = sources,
        scanMutex = Mutex(),
        io = Dispatchers.Default,
        probeTimeoutMs = 150,
        elapsedRealtime = { System.nanoTime() / 1_000_000L },
        log = NoopAppLogger
    )

    @Test
    fun `a never-returning probe lets the caller resume and caps stuck probes`() = runBlocking {
        val probe = probe()

        // First run: the probe hangs inside the native call; the caller must
        // still return after the timeout instead of blocking forever.
        withTimeout(5_000) { probe.run() }
        assertEquals("one probe hung", 1, sources.probesStarted)

        // Second run: one more probe (still below the stuck cap).
        withTimeout(5_000) { probe.run() }
        assertEquals(2, sources.probesStarted)

        // Stuck cap reached: no further probing happens at all.
        withTimeout(5_000) { probe.run() }
        assertEquals("stuck probes must stop probing", 2, sources.probesStarted)
        assertEquals("the row query is skipped once capped", 2, sources.rowsServed)
    }

    private class HangingSources : ScanSources {
        val hang = CompletableDeferred<Unit>()
        var rowsServed = 0
        var probesStarted = 0

        override suspend fun safZeroDurationRows(limit: Int): List<SafProbeRow> {
            rowsServed++
            return if (rowsServed <= 4) {
                listOf(SafProbeRow("k$rowsServed", "content://tree/x/doc/$rowsServed", 10L))
            } else emptyList()
        }

        override suspend fun probeDurationMs(uri: String): Long {
            probesStarted++
            hang.await()
            return 1_000L
        }

        override suspend fun scanMediaStore(): MediaStoreScan? = null

        override suspend fun scanSafTree(tree: String): SafScan = object : SafScan {
            override val rows: List<MediaEntity> = emptyList()
            override val errors: List<String> = emptyList()
            override val rootAccessDenied = false
            override val incomplete = false
        }

        override suspend fun dupCandidatesExist(): Boolean = false
        override suspend fun runDupFinder() {}
    }
}
