package dev.nextplayer.ffmpeg

import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Runs the JNI bridge to the Lean-verified parsers on a device. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class FfmpegVerifiedInstrumentedTest {

    @Test
    fun parsesHeadersOnDevice() {
        assumeTrue("The native library is not in this test APK", FfmpegLibrary.isAvailable())

        val nal = FfmpegVerified.parseH264NalHeader(byteArrayOf(0x67))
        assertNotNull(nal)
        assertEquals(7, nal!!.nalUnitType)
        assertEquals(3, nal.nalRefIdc)
        assertNull(FfmpegVerified.parseH264NalHeader(byteArrayOf(0xE7.toByte())))

        val sps = FfmpegVerified.parseH264SpsHeader(byteArrayOf(0x42, 0xC0.toByte(), 0x1F, 0xDA.toByte()))
        assertNotNull(sps)
        assertEquals(0x42, sps!!.profileIdc)
        assertEquals(25, sps.bitsConsumed)

        val adts = FfmpegVerified.parseAacAdtsHeader(adtsFrame())
        assertNotNull(adts)
        assertEquals(100, adts!!.frameLength)
        assertEquals(4, adts.samplingFrequencyIndex)
        assertEquals(2, adts.channelConfiguration)

        assertEquals(
            byteArrayOf(0, 0, 1, 0, 0, 2),
            FfmpegVerified.unescapeH264Rbsp(byteArrayOf(0, 0, 3, 1, 0, 0, 3, 2)),
        )
    }

    @Test
    fun severalThreadsInitializeTheBridgeAtOnce() {
        assumeTrue("The native library is not in this test APK", FfmpegLibrary.isAvailable())

        val threads = 8
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val failures = AtomicInteger()
        val workers = List(threads) {
            Thread {
                try {
                    start.await()
                    repeat(200) {
                        val nal = FfmpegVerified.parseH264NalHeader(byteArrayOf(0x67))
                        if (nal == null || nal.nalUnitType != 7 || nal.nalRefIdc != 3) failures.incrementAndGet()
                        val adts = FfmpegVerified.parseAacAdtsHeader(adtsFrame())
                        if (adts == null || adts.frameLength != 100) failures.incrementAndGet()
                    }
                } catch (e: Throwable) {
                    failures.incrementAndGet()
                } finally {
                    done.countDown()
                }
            }
        }
        workers.forEach { it.start() }
        start.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS))
        assertEquals(0, failures.get())
    }

    private fun adtsFrame(): ByteArray = ByteArray(100).also { frame ->
        frame[0] = 0xFF.toByte()
        frame[1] = 0xF1.toByte()
        frame[2] = 0x50
        frame[3] = 0x80.toByte()
        frame[4] = 0x0C
        frame[5] = 0x9F.toByte()
        frame[6] = 0xFC.toByte()
    }
}
