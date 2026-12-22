package app.player.core.model

object AudioFxPresets {

    const val MB_PER_DB = 100

    val PRESETS = listOf(
        "flat", "bass", "vocal", "rock", "pop", "jazz", "classic", "dance", "hall", "custom"
    )

    val PRESET_CURVES: Map<String, List<Pair<Int, Int>>> = mapOf(
        "flat" to listOf(60 to 0, 250 to 0, 1000 to 0, 4000 to 0, 16000 to 0),
        "bass" to listOf(60 to 9, 250 to 7, 1000 to 2, 4000 to 0, 16000 to 0),
        "vocal" to listOf(60 to -2, 250 to 0, 1000 to 4, 4000 to 5, 16000 to 3),
        "rock" to listOf(60 to 6, 250 to 4, 1000 to -2, 4000 to 3, 16000 to 7),
        "pop" to listOf(60 to -1, 250 to 3, 1000 to 5, 4000 to 3, 16000 to -1),
        "jazz" to listOf(60 to 4, 250 to 2, 1000 to -1, 4000 to 2, 16000 to 5),
        "classic" to listOf(60 to 5, 250 to 3, 1000 to -2, 4000 to -1, 16000 to 4),
        "dance" to listOf(60 to 8, 250 to 6, 1000 to 0, 4000 to 2, 16000 to -2),
        "hall" to listOf(60 to 5, 250 to 4, 1000 to 3, 4000 to 4, 16000 to 6)
    )

    fun interpolatedBands(preset: String, freqsHz: IntArray): IntArray {
        val curve = PRESET_CURVES[preset] ?: return IntArray(freqsHz.size)
        return IntArray(freqsHz.size) {
            interpolateDb(curve, freqsHz[it]) * MB_PER_DB
        }
    }

    fun clampedToRange(levels: IntArray, minMb: Int, maxMb: Int): IntArray =
        IntArray(levels.size) { i -> levels[i].coerceIn(minMb, maxMb) }

    private fun interpolateDb(curve: List<Pair<Int, Int>>, freq: Int): Int {
        if (curve.isEmpty()) return 0
        if (freq <= curve.first().first) return curve.first().second
        if (freq >= curve.last().first) return curve.last().second
        for (i in 0 until curve.size - 1) {
            val (f1, g1) = curve[i]
            val (f2, g2) = curve[i + 1]
            if (freq in f1..f2) {
                val t = (freq - f1).toFloat() / (f2 - f1)
                return (g1 + t * (g2 - g1)).toInt()
            }
        }
        return 0
    }
}
