package app.player.feature.audio

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.max
import kotlin.math.min
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.Locale
import app.player.feature.player_audio.R
import app.player.core.model.AudioFxState
import app.player.core.model.AudioFxPresets
import app.player.core.model.EqualizerInfo
import app.player.core.model.PREAMP_MAX_MB
import app.player.core.model.Pitch
import app.player.core.model.VoicePresets
import app.player.ui.common.ScreenHeader
import app.player.playback.client.PlayerConnection

@Composable
fun AudioFxScreen(
    conn: PlayerConnection,
    onBack: () -> Unit,

    feature: app.player.feature.audio.AudioFxFeature
) {
    val vm: AudioFxViewModel = viewModel(factory = feature.viewModelFactory(conn))
    val ui by vm.ui.collectAsStateWithLifecycle()

    val state = ui.local ?: AudioFxState()

    val loaded = ui.local != null
    // Master bypass: effect controls are dimmed and disabled while OFF (A/B compare).
    val effectsEnabled = loaded && state.enabled

    val info: EqualizerInfo? = ui.eqInfo
    val freqs = info?.freqs
    val bassSupported = info?.bassSupported == true
    val virtSupported = info?.virtSupported == true
    val preampSupported = info?.preampSupported == true

    val freqsArray = freqs?.toFloatArray()
    val bands: List<Int> = audioFxBands(state, freqsArray)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {

        ScreenHeader(
            title = stringResource(R.string.eq_title),
            onBack = onBack,
            actions = {
                TextButton(
                    enabled = loaded,
                    onClick = { vm.updateNow(AudioFxState()) }
                ) {
                    Text(stringResource(R.string.eq_reset))
                }
            }
        )

        // Master bypass for A/B comparison of the whole effects chain.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.eq_master),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge
            )
            Switch(
                checked = state.enabled,
                enabled = loaded,
                onCheckedChange = { on ->
                    vm.updateNow(state.copy(enabled = on))
                }
            )
        }

        // Preset row: the menu is anchored inside the Box around the value
        // button (H3) instead of floating off the Row's left edge.
        var presetMenu by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.eq_preset), modifier = Modifier.weight(1f))
            Box {
                TextButton(enabled = loaded, onClick = { presetMenu = true }) {
                    Text(presetLabel(state.preset))
                }
                DropdownMenu(expanded = presetMenu, onDismissRequest = { presetMenu = false }) {
                    AudioFxPresets.PRESETS.forEach { preset ->
                        DropdownMenuItem(
                            text = { Text(presetLabel(preset)) },
                            onClick = {
                                presetMenu = false
                                // H3: switching to Custom must seed the custom band
                                // curve from the currently active preset, not drop to 0.
                                if (preset == "custom" && state.preset != "custom") {
                                    vm.updateNow(
                                        state.copy(preset = "custom", customBands = bands)
                                    )
                                } else {
                                    vm.updateNow(state.copy(preset = preset))
                                }
                            }
                        )
                    }
                }
            }
        }

        // Voice character row: same Box anchoring fix (H3).
        var voiceMenu by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.voice_preset), modifier = Modifier.weight(1f))
            Box {
                TextButton(enabled = loaded, onClick = { voiceMenu = true }) {
                    Text(voicePresetLabel(state.voicePreset))
                }
                DropdownMenu(expanded = voiceMenu, onDismissRequest = { voiceMenu = false }) {
                    // H3: Manual must stay reachable from the menu to leave presets.
                    DropdownMenuItem(
                        text = { Text(voicePresetLabel(VoicePresets.MANUAL)) },
                        onClick = {
                            voiceMenu = false
                            vm.updateNow(state.copy(voicePreset = VoicePresets.MANUAL))
                        }
                    )
                    VoicePresets.SELECTABLE.forEach { voice ->
                        DropdownMenuItem(
                            enabled = info?.voiceFallback != true,
                            text = { Text(voicePresetLabel(voice.id)) },
                            onClick = {
                                voiceMenu = false
                                vm.updateNow(state.copy(voicePreset = voice.id))
                            }
                        )
                    }
                }
            }
        }

        if (info?.voiceFallback == true) {
            Text(
                stringResource(R.string.voice_filter_unavailable),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
            )
            // H8-2: explicit retry so a stale crash marker does not permanently
            // disable the native voice engine until the next app update. Routed
            // through the VM so eqInfo refreshes right away, even while paused.
            TextButton(
                onClick = { vm.retryNativeVoiceEngine() },
                modifier = Modifier.padding(horizontal = 12.dp)
            ) {
                Text(stringResource(R.string.voice_retry_native))
            }
        }

        // Retry feedback: the request was sent; the effect lands on the next
        // track or after the audio sink is rebuilt (a native reload only takes
        // effect when the pipeline is reconfigured).
        if (ui.nativeRetryTick > 0L) {
            LaunchedEffect(ui.nativeRetryTick) {
                kotlinx.coroutines.delay(6_000L)
                vm.clearRetryFeedback()
            }
            Text(
                stringResource(R.string.voice_retry_sent),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp)
            )
        }

        if (state.voicePreset != VoicePresets.NORMAL && state.voicePreset != VoicePresets.MANUAL) {
            LabeledSlider(
                label = stringResource(R.string.voice_intensity),
                valueText = stringResource(R.string.value_percent, state.voiceIntensity),
                fraction = state.voiceIntensity / 100f,
                enabled = effectsEnabled,
                onChange = { fraction -> vm.edit { it.copy(voiceIntensity = (fraction * 100).toInt()) } },
                onFinish = { vm.persist() }
            )
        }

        if (ui.eqRetrying && freqs == null) {

            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(Modifier.size(32.dp))
            }
        } else if (freqs != null && freqs.isNotEmpty() && info.rangeMax > info.rangeMin) {
            val min = info.rangeMin
            val max = info.rangeMax
            freqs.forEachIndexed { index, freq ->

                val value = bands.getOrElse(index) { 0 }.coerceIn(min, max)
                BipolarBandSlider(
                    freqText = formatBandFrequency(freq),
                    valueMb = value,
                    minMb = min,
                    maxMb = max,
                    enabled = effectsEnabled,
                    onValue = { milliBels ->
                        val newBands = List(freqs.size) { i ->
                            if (i == index) milliBels else bands.getOrElse(i) { 0 }
                        }
                        vm.edit { it.copy(preset = "custom", customBands = newBands) }
                    },
                    onFinish = { vm.persist() },
                    onReset = {
                        // Double-tap resets this band to 0 dB.
                        val newBands = List(freqs.size) { i ->
                            if (i == index) 0 else bands.getOrElse(i) { 0 }
                        }
                        vm.updateNow(state.copy(preset = "custom", customBands = newBands))
                    }
                )
            }
        } else {
            Text(
                stringResource(R.string.eq_not_supported),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp)
            )
        }

        if (preampSupported) {
            LabeledSlider(
                label = stringResource(R.string.eq_preamp),
                valueText = String.format(Locale.US, "+%.1f dB", state.preamp / 100f),
                fraction = (state.preamp / PREAMP_MAX_MB.toFloat()).coerceIn(0f, 1f),
                enabled = effectsEnabled,
                onChange = { fraction ->
                    vm.edit { it.copy(preamp = (fraction * PREAMP_MAX_MB).toInt()) }
                },
                onFinish = { vm.persist() }
            )
        }

        if (bassSupported) {
            LabeledSlider(
                label = stringResource(R.string.eq_bass),
                valueText = stringResource(R.string.value_percent, state.bass / 10),
                fraction = state.bass / 1000f,
                enabled = effectsEnabled,
                onChange = { fraction -> vm.edit { it.copy(bass = (fraction * 1000).toInt()) } },
                onFinish = { vm.persist() }
            )
        }

        if (virtSupported) {
            LabeledSlider(
                label = stringResource(R.string.eq_virtualizer),
                valueText = stringResource(R.string.value_percent, state.virt / 10),
                fraction = state.virt / 1000f,
                enabled = effectsEnabled,
                onChange = { fraction -> vm.edit { it.copy(virt = (fraction * 1000).toInt()) } },
                onFinish = { vm.persist() }
            )
        }

        val effectivePitch = state.effectivePitch
        LabeledSlider(
            label = stringResource(R.string.pitch),
            valueText = stringResource(
                R.string.value_multiplier,
                String.format(Locale.US, "%.2f", effectivePitch)
            ),
            fraction = Pitch.toFraction(effectivePitch),
            enabled = effectsEnabled,
            steps = Pitch.SLIDER_STEPS,
            onChange = { fraction ->
                val newPitch = Pitch.fromFraction(fraction)
                vm.edit { it.copy(voicePreset = VoicePresets.MANUAL, pitch = newPitch) }

                vm.setPitchLive(newPitch)
            },
            onFinish = {
                vm.persist()
            },
            onReset = {
                vm.updateNow(state.copy(voicePreset = VoicePresets.MANUAL, pitch = 1f))
                vm.setPitchLive(1f)
            }
        )

        Spacer(Modifier.size(32.dp))
    }
}

/** Formats a band center frequency: 60 -> "60 Hz", 3600 -> "3.6 kHz", 14000 -> "14 kHz". */
internal fun formatBandFrequency(freqHz: Float): String {
    val hz = freqHz
    return if (hz < 1000f) "${hz.toInt()} Hz"
    else {
        val k = hz / 1000f
        val text = if (k >= 10f) "${k.toInt()}" else String.format(Locale.US, "%.1f", k)
        "$text kHz"
    }
}

private const val PERSIST_DEBOUNCE_MS = 300L

/**
 * Center-origin bipolar band slider: a 0 dB tick in the middle, the active fill
 * drawn from the center to the thumb, a dB readout, and double-tap-to-reset.
 */
@Composable
private fun BipolarBandSlider(
    freqText: String,
    valueMb: Int,
    minMb: Int,
    maxMb: Int,
    enabled: Boolean,
    onValue: (Int) -> Unit,
    onFinish: () -> Unit,
    onReset: () -> Unit
) {
    val fraction = if (maxMb > minMb) (valueMb - minMb).toFloat() / (maxMb - minMb) else 0.5f
    // Fraction where 0 dB sits: NOT 0.5 when the band range is asymmetric
    // (e.g. -1200..+1500 mB), so the tick and fill follow the real zero point.
    val zeroFraction = (
        if (maxMb > minMb) (-minMb).toFloat() / (maxMb - minMb) else 0.5f
        ).coerceIn(0f, 1f)
    val clamped = fraction.coerceIn(0f, 1f)
    val sliderState = rememberSliderState(
        value = clamped,
        trackRange = 0f..1f
    )
    val a11yLabel = freqText

    // Persist after any user edit: a tap may not show up as a drag transition.
    var editCount by remember { mutableIntStateOf(0) }
    val onFinishNow by rememberUpdatedState(onFinish)
    var unsaved by remember { mutableStateOf(false) }
    LaunchedEffect(editCount) {
        if (editCount == 0) return@LaunchedEffect
        delay(PERSIST_DEBOUNCE_MS)
        snapshotFlow { sliderState.isDragging }.first { !it }
        unsaved = false
        onFinishNow()
    }
    // Leaving the screen inside the debounce window must not drop the edit.
    DisposableEffect(Unit) { onDispose { if (unsaved) onFinishNow() } }

    // Sync the thumb to external value changes (preset switch, restore defaults,
    // double-tap reset): rememberSliderState only seeds the first value.
    LaunchedEffect(clamped) {
        if (!sliderState.isDragging && sliderState.value != clamped) {
            sliderState.value = clamped
        }
    }

    // Read through rememberUpdatedState so the gesture lambda, keyed on freqText
    // only, never captures a stale enabled/onReset from the first composition.
    val enabledNow by rememberUpdatedState(enabled)
    val onResetNow by rememberUpdatedState(onReset)

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 2.dp)
            .pointerInput(freqText) {
                detectTapGestures(onDoubleTap = { if (enabledNow) onResetNow() })
            }
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                freqText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                String.format(Locale.US, "%+.1f dB", valueMb / 100f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Slider(
            state = sliderState,
            enabled = enabled,
            onValueChange = {
                val f = it.coerceIn(0f, 1f)
                sliderState.value = f
                if (enabled) {
                    val milliBels = (minMb + f * (maxMb - minMb)).toInt()
                    onValue(milliBels)
                    unsaved = true
                    editCount++
                }
            },
            thumb = {
                Box(
                    Modifier
                        .size(10.dp)
                        .background(Color(0xB3FFFFFF), CircleShape)
                        .border(1.dp, Color(0x66FFFFFF), CircleShape)
                )
            },
            track = { state ->
                val f = state.value.coerceIn(0f, 1f)
                val lower = min(f, zeroFraction)
                val upper = max(f, zeroFraction)
                BoxWithConstraints(
                    Modifier
                        .padding(horizontal = 5.dp)
                        .fillMaxWidth()
                        .height(3.dp)
                ) {
                    val trackWidth = maxWidth
                    // Full-width muted rail.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .background(Color(0x33888888))
                    )
                    // Active fill strictly between the 0 dB tick and the thumb,
                    // growing outward from the actual zero point.
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = trackWidth * lower)
                            .width(trackWidth * (upper - lower))
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.8f))
                    )
                    // 0 dB tick at the REAL zero fraction (asymmetric ranges).
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .offset(x = (trackWidth * zeroFraction - 1.dp).coerceAtLeast(0.dp))
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(Color(0xB3FFFFFF))
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics {
                    contentDescription = a11yLabel
                    stateDescription = String.format(Locale.US, "%+.1f dB", valueMb / 100f)
                }
        )
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    fraction: Float,
    enabled: Boolean = true,
    onChange: (Float) -> Unit,
    onFinish: () -> Unit = {},
    steps: Int = 0,
    onReset: (() -> Unit)? = null
) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f))
            if (onReset != null) {
                TextButton(enabled = enabled, onClick = onReset) {
                    Text(stringResource(R.string.value_multiplier, "1.00"))
                }
            }
            Text(
                valueText,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Slider(
            enabled = enabled,
            value = fraction.coerceIn(0f, 1f),
            steps = steps,
            onValueChange = onChange,
            onValueChangeFinished = onFinish,

            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = label }
        )
    }
}

@Composable
private fun presetLabel(preset: String): String = stringResource(
    when (preset) {
        "flat" -> R.string.preset_flat
        "bass" -> R.string.preset_bass
        "vocal" -> R.string.preset_vocal
        "rock" -> R.string.preset_rock
        "pop" -> R.string.preset_pop
        "jazz" -> R.string.preset_jazz
        "classic" -> R.string.preset_classic
        "dance" -> R.string.preset_dance
        "hall" -> R.string.preset_hall
        else -> R.string.preset_custom
    }
)

@Composable
private fun voicePresetLabel(id: String): String = stringResource(
    when (id) {
        "monster" -> R.string.voice_monster
        "male_deep" -> R.string.voice_male_deep
        "male" -> R.string.voice_male
        "normal" -> R.string.voice_normal
        "female" -> R.string.voice_female
        "female_soft" -> R.string.voice_female_soft
        "child" -> R.string.voice_child
        "child_very" -> R.string.voice_child_very
        else -> R.string.voice_manual
    }
)
