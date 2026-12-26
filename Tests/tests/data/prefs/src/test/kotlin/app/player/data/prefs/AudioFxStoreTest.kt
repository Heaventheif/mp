package app.player.data.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.core.DataStore
import app.player.core.model.AudioFxState
import app.player.core.model.Pitch
import app.player.core.model.VoicePresets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Preference persistence contracts. Special attention to persisted PITCH values
 * (D-25): values up to 1.6 must survive round-trips unchanged with today's model;
 * the D-25 raise to 1.85 must keep that true (see PitchD25RequirementTest).
 *
 * Timing: the 180 ms debounce (AudioFxStore.MANUAL_PITCH_DEBOUNCE_MS) is exercised
 * with real time. Negative assertions run strictly before the 180 ms mark; positive
 * assertions poll with a bounded deadline instead of a fixed sleep.
 */
class AudioFxStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var file: File
    private lateinit var dsScope: CoroutineScope
    private lateinit var writeScope: CoroutineScope

    @Before
    fun setUp() {
        file = tmp.newFile("audiofx.preferences_pb")
        dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        writeScope.cancel()
        dsScope.cancel()
    }

    private fun newStore(): AudioFxStore {
        val ds = PreferenceDataStoreFactory.create(
            // mirrors the production `preferencesDataStore` delegate which installs
            // ReplaceFileCorruptionHandler { emptyPreferences() }
            corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
                androidx.datastore.preferences.core.emptyPreferences()
            },
            scope = dsScope,
            produceFile = { file },
        )
        return AudioFxStore(ds = ds, writeScope = writeScope)
    }

    private fun stateNow(s: AudioFxStore): AudioFxState = runBlocking { s.flow.first() }

    private fun awaitPred(
        s: AudioFxStore,
        deadlineMs: Long = 5000,
        pred: (AudioFxState) -> Boolean,
    ): AudioFxState {
        val t0 = System.currentTimeMillis()
        var st = stateNow(s)
        while (!pred(st)) {
            if (System.currentTimeMillis() - t0 > deadlineMs) {
                throw AssertionError("timeout waiting for preference state; last: $st")
            }
            Thread.sleep(10)
            st = stateNow(s)
        }
        return st
    }

    @Test
    fun `defaults when nothing is stored`() {
        val s = newStore()
        val state = stateNow(s)
        assertEquals("flat", state.preset)
        assertEquals(1f, state.pitch)
        assertEquals("normal", state.voicePreset)
        assertEquals(100, state.voiceIntensity)
        assertEquals(0, state.bass)
        assertEquals(0, state.virt)
        assertTrue(state.customBands.isEmpty())
    }

    @Test
    fun `set persists full state and flows it back`() {
        val s = newStore()
        val target = AudioFxState(
            preset = "rock", customBands = listOf(1, 2, 3, 4, 5),
            bass = 3, virt = 7, pitch = 1.25f,
            voicePreset = "child_very", voiceIntensity = 60,
        )
        runBlocking { s.set(target) }
        assertEquals(target, stateNow(s))
    }

    @Test
    fun `setPitch persists grid-quantized pitch and switches voice preset to MANUAL`() {
        val s = newStore()
        runBlocking { s.setPitch(1.234f) }
        // 1.234 * 20 = 24.68 -> round 25 -> 1.25
        val state = stateNow(s)
        assertEquals(1.25f, state.pitch)
        assertEquals(VoicePresets.MANUAL, state.voicePreset)
    }

    @Test
    fun `stored pitch values up to 16 survive unchanged (D-25 compat)`() {
        val s = newStore()
        runBlocking { s.setPitch(1.6f) }
        assertEquals(1.6f, stateNow(s).pitch)
        runBlocking { s.setPitch(0.4f) }
        assertEquals(0.4f, stateNow(s).pitch)
        // D-25 (Phase 3): values up to the raised MAX 1.85 are kept as-is
        runBlocking { s.setPitch(1.7f) }
        assertEquals(1.7f, stateNow(s).pitch)
        runBlocking { s.setPitch(1.85f) }
        assertEquals(1.85f, stateNow(s).pitch)
        // values above MAX clamp to MAX
        runBlocking { s.setPitch(2.0f) }
        assertEquals(Pitch.MAX, stateNow(s).pitch)
    }

    @Test
    fun `legacy inference - pitch different from 1 with no voice preset means MANUAL`() {
        val s = newStore()
        runBlocking { s.setPitch(1.5f) }
        assertEquals(VoicePresets.MANUAL, stateNow(s).voicePreset)
    }

    @Test
    fun `unknown stored voice preset falls back to NORMAL`() {
        val s = newStore()
        runBlocking { s.set(AudioFxState(pitch = 1f, voicePreset = "garbage")) }
        assertEquals("normal", stateNow(s).voicePreset)
    }

    @Test
    fun `voice intensity is clamped to 0-100 on write`() {
        val s = newStore()
        runBlocking { s.set(AudioFxState(voiceIntensity = 150)) }
        assertEquals(100, stateNow(s).voiceIntensity)
        runBlocking { s.set(AudioFxState(voiceIntensity = -3)) }
        assertEquals(0, stateNow(s).voiceIntensity)
    }

    @Test
    fun `postPitch is debounced by 180 ms`() {
        val s = newStore()
        s.postPitch(1.4f)
        // strictly before the 180 ms mark: nothing persisted yet
        Thread.sleep(100)
        assertNotEquals(1.4f, stateNow(s).pitch)
        // after the debounce window the value lands
        val st = awaitPred(s, pred = { it.pitch == 1.4f })
        assertEquals(VoicePresets.MANUAL, st.voicePreset)
    }

    @Test
    fun `a newer postPitch replaces the pending one`() {
        val s = newStore()
        s.postPitch(1.4f)
        Thread.sleep(100)
        s.postPitch(0.5f) // cancels and replaces the first
        val st = awaitPred(s, pred = { it.pitch == 0.5f })
        assertEquals(0.5f, st.pitch)
    }

    @Test
    fun `set cancels a pending debounced pitch write`() {
        val s = newStore()
        s.postPitch(1.4f)
        Thread.sleep(50)
        runBlocking { s.set(AudioFxState(preset = "rock", pitch = 1f)) }
        Thread.sleep(400) // let any surviving debounced write land, if the cancel failed
        val st = stateNow(s)
        assertEquals(1f, st.pitch)
        assertEquals("rock", st.preset)
    }

    @Test
    fun `corrupted file recovers to defaults via corruption handler`() {
        val s = newStore()
        // corrupt the file BEFORE the first read: the store must fall back to defaults
        file.writeBytes(byteArrayOf(0x0, 0x1, 0x2, 0x3, 0x4, 0x5, 0x6, 0x7))
        val state = stateNow(s)
        assertEquals("flat", state.preset)
        assertEquals(1f, state.pitch)
        assertEquals(100, state.voiceIntensity)
    }

    @Test
    fun `concurrent sets serialize - final state is one coherent write`() {
        val s = newStore()
        val a = AudioFxState(preset = "rock", bass = 1)
        val b = AudioFxState(preset = "jazz", bass = 2)
        runBlocking {
            val jobs = listOf(
                launch { s.set(a) },
                launch { s.set(b) },
            )
            jobs.joinAll()
        }
        val final = stateNow(s)
        assertTrue(
            "final state must equal exactly one of the two writes, was $final",
            (final == a) xor (final == b),
        )
    }

    @Test
    fun `raw out-of-range stored pitch is clamped on read`() {
        val s = newStore()
        runBlocking {
            val dsField = AudioFxStore::class.java.getDeclaredField("ds")
            dsField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val ds = dsField.get(s) as DataStore<Preferences>
            ds.edit { it[floatPreferencesKey("pitch")] = 9f }
        }
        val state = stateNow(s)
        assertTrue("raw 9f must clamp on read, was ${state.pitch}", state.pitch <= Pitch.MAX + 1e-6f)
        assertEquals(Pitch.MAX, state.pitch)
    }

    @Test
    fun `stored preamp above the new ceiling is clamped on read`() = runBlocking {
        val store = newStore()
        store.set(AudioFxState(preamp = 6000))
        assertEquals(600, stateNow(store).preamp)
    }
}
