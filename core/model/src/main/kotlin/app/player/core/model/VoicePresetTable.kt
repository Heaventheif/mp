package app.player.core.model

internal object VoicePresetTable {
    val PRESETS: List<VoiceParams> = listOf(
        VoiceParams(
            id = "monster",
            pitchSemitones = -12.0f,
            formantSemitones = -7.2f,
            tonalityHz = 6000.0f,
            gainDb = 0.0f,
            bands = listOf(
                EqBand(100.0f, 2.5f, 0.7f, 1),
                EqBand(500.0f, -2.0f, 0.9f, 0),
                EqBand(2200.0f, 1.5f, 1.0f, 0),
                EqBand(7000.0f, -2.5f, 0.7f, 2),
            )
        ),
        VoiceParams(
            id = "male_deep",
            pitchSemitones = -7.0f,
            formantSemitones = -4.2f,
            tonalityHz = 7000.0f,
            gainDb = 0.0f,
            bands = listOf(
                EqBand(120.0f, 2.0f, 0.7f, 1),
                EqBand(450.0f, -1.5f, 0.9f, 0),
                EqBand(2500.0f, 1.0f, 1.0f, 0),
                EqBand(8000.0f, -1.5f, 0.7f, 2),
            )
        ),
        VoiceParams(
            id = "male",
            pitchSemitones = -3.0f,
            formantSemitones = -1.8f,
            tonalityHz = 8000.0f,
            gainDb = 0.0f,
            bands = listOf(
                EqBand(130.0f, 1.5f, 0.7f, 1),
                EqBand(500.0f, -1.0f, 0.9f, 0),
                EqBand(2600.0f, 0.5f, 1.0f, 0),
                EqBand(8500.0f, -1.0f, 0.7f, 2),
            )
        ),
        VoiceParams(
            id = "normal",
            pitchSemitones = 0.0f,
            formantSemitones = 0.0f,
            tonalityHz = 10000.0f,
            gainDb = 0.0f,
            bands = listOf(
                EqBand(150.0f, 0.0f, 0.7f, 1),
                EqBand(600.0f, 0.0f, 0.9f, 0),
                EqBand(2800.0f, 0.0f, 1.0f, 0),
                EqBand(9000.0f, 0.0f, 0.7f, 2),
            )
        ),
        VoiceParams(
            id = "female",
            pitchSemitones = 3.0f,
            formantSemitones = 1.8f,
            tonalityHz = 9000.0f,
            gainDb = 0.0f,
            bands = listOf(
                EqBand(150.0f, -1.0f, 0.7f, 1),
                EqBand(700.0f, 1.0f, 0.9f, 0),
                EqBand(3000.0f, 1.5f, 1.0f, 0),
                EqBand(9000.0f, 1.5f, 0.7f, 2),
            )
        ),
        VoiceParams(
            id = "female_soft",
            pitchSemitones = 5.0f,
            formantSemitones = 3.0f,
            tonalityHz = 8000.0f,
            gainDb = 0.0f,
            bands = listOf(
                EqBand(160.0f, -1.5f, 0.7f, 1),
                EqBand(750.0f, 0.5f, 0.9f, 0),
                EqBand(3200.0f, 2.0f, 1.0f, 0),
                EqBand(10000.0f, 2.5f, 0.7f, 2),
            )
        ),
        VoiceParams(
            id = "child",
            pitchSemitones = 7.0f,
            formantSemitones = 4.2f,
            tonalityHz = 9000.0f,
            gainDb = 0.0f,
            bands = listOf(
                EqBand(180.0f, -2.0f, 0.7f, 1),
                EqBand(800.0f, 1.0f, 0.9f, 0),
                EqBand(3500.0f, 2.5f, 1.0f, 0),
                EqBand(9500.0f, 2.0f, 0.7f, 2),
            )
        ),
        VoiceParams(
            id = "child_very",
            pitchSemitones = 10.5f,
            formantSemitones = 5.5f,
            tonalityHz = 8500.0f,
            gainDb = 0.0f,
            bands = listOf(
                EqBand(200.0f, -2.5f, 0.7f, 1),
                EqBand(900.0f, 1.5f, 0.9f, 0),
                EqBand(4000.0f, 2.5f, 1.0f, 0),
                EqBand(9000.0f, 1.5f, 0.7f, 2),
            )
        ),
    )
}
