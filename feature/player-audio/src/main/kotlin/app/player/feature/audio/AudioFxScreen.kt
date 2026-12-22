package app.player.feature.audio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.player.feature.player_audio.R
import app.player.core.model.AudioFxState
import app.player.core.model.AudioFxPresets
import app.player.core.model.Pitch
import app.player.core.model.VoicePresets
import app.player.ui.common.AutoMirroredBackIcon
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

    val freqs: FloatArray? = ui.eqInfo?.getFloatArray("freqs")
    val range: IntArray? = ui.eqInfo?.getIntArray("range")
    val bassSupported = ui.eqInfo?.getBoolean("bassSupported") == true
    val virtSupported = ui.eqInfo?.getBoolean("virtSupported") == true

    val bands: List<Int> = audioFxBands(state, freqs)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
    ) {

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                AutoMirroredBackIcon(stringResource(R.string.back))
            }
            Text(
                stringResource(R.string.eq_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 8.dp)
            )
            Spacer(Modifier.weight(1f))
            TextButton(
                enabled = loaded,
                onClick = {

                    vm.updateNow(AudioFxState())
                }
            ) {
                Text(stringResource(R.string.eq_reset))
            }
        }

        var presetMenu by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.eq_preset), modifier = Modifier.weight(1f))
            TextButton(enabled = loaded, onClick = { presetMenu = true }) {
                Text(presetLabel(state.preset))
            }
            DropdownMenu(expanded = presetMenu, onDismissRequest = { presetMenu = false }) {
                AudioFxPresets.PRESETS.forEach { preset ->
                    DropdownMenuItem(
                        text = { Text(presetLabel(preset)) },
                        onClick = {
                            presetMenu = false
                            vm.updateNow(state.copy(preset = preset))
                        }
                    )
                }
            }
        }

        var voiceMenu by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.voice_preset), modifier = Modifier.weight(1f))
            TextButton(enabled = loaded, onClick = { voiceMenu = true }) {
                Text(voicePresetLabel(state.voicePreset))
            }
            DropdownMenu(expanded = voiceMenu, onDismissRequest = { voiceMenu = false }) {
                VoicePresets.SELECTABLE.forEach { voice ->
                    DropdownMenuItem(
                        text = { Text(voicePresetLabel(voice.id)) },
                        onClick = {
                            voiceMenu = false

                            vm.updateNow(state.copy(voicePreset = voice.id))
                        }
                    )
                }
            }
        }

        if (ui.eqInfo?.getBoolean("voiceFallback") == true) {
            Text(
                stringResource(R.string.voice_filter_unavailable),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
            )
        }

        if (state.voicePreset != VoicePresets.NORMAL && state.voicePreset != VoicePresets.MANUAL) {
            LabeledSlider(
                label = stringResource(R.string.voice_intensity),
                valueText = stringResource(R.string.value_percent, state.voiceIntensity),
                fraction = state.voiceIntensity / 100f,
                enabled = loaded,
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
        } else if (freqs != null && range != null && freqs.isNotEmpty() && range.size >= 2) {
            val min = range[0]
            val max = range[1]
            freqs.forEachIndexed { index, freq ->

                val value = bands.getOrElse(index) { 0 }.coerceIn(min, max)
                Column(Modifier.padding(horizontal = 24.dp)) {
                    val bandLabel = stringResource(R.string.hz_value, freq.toInt())
                    Text(

                        bandLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        enabled = loaded,
                        value = if (max > min) (value - min).toFloat() / (max - min) else 0f,
                        onValueChange = { fraction ->
                            val milliBels = min + (fraction * (max - min)).toInt()
                            val newBands = List(freqs.size) { i ->
                                if (i == index) milliBels else bands.getOrElse(i) { 0 }
                            }
                            vm.edit { it.copy(preset = "custom", customBands = newBands) }
                        },
                        onValueChangeFinished = { vm.persist() },

                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = bandLabel }
                    )
                }
            }
        } else {
            Text(
                stringResource(R.string.eq_not_supported),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp)
            )
        }

        if (bassSupported) {
            LabeledSlider(
                label = stringResource(R.string.eq_bass),
                valueText = "${state.bass}",
                fraction = state.bass / 1000f,
                enabled = loaded,
                onChange = { fraction -> vm.edit { it.copy(bass = (fraction * 1000).toInt()) } },
                onFinish = { vm.persist() }
            )
        }

        if (virtSupported) {
            LabeledSlider(
                label = stringResource(R.string.eq_virtualizer),
                valueText = "${state.virt}",
                fraction = state.virt / 1000f,
                enabled = loaded,
                onChange = { fraction -> vm.edit { it.copy(virt = (fraction * 1000).toInt()) } },
                onFinish = { vm.persist() }
            )
        }

        val effectivePitch = state.effectivePitch
        LabeledSlider(
            label = stringResource(R.string.pitch),
            valueText = stringResource(
                R.string.value_multiplier,
                String.format(java.util.Locale.US, "%.2f", effectivePitch)
            ),
            fraction = Pitch.toFraction(effectivePitch),
            enabled = loaded,
            steps = Pitch.SLIDER_STEPS,
            onChange = { fraction ->
                val newPitch = Pitch.fromFraction(fraction)
                vm.edit { it.copy(voicePreset = VoicePresets.MANUAL, pitch = newPitch) }

                vm.setPitchLive(newPitch)
            },
            onFinish = {

                vm.persist()
            }
        )

        Spacer(Modifier.size(32.dp))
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
    steps: Int = 0
) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(label, modifier = Modifier.weight(1f))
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
