package app.player.feature.video

import app.player.core.model.OnlineSubtitle

class LastSearchCache constructor(private val capacity: Int) {
    private val lru = object : LinkedHashMap<String, Pair<String, List<OnlineSubtitle>>>(
        16, 0.75f, true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, List<OnlineSubtitle>>>): Boolean =
            size > capacity
    }

    @Synchronized fun get(key: String): Pair<String, List<OnlineSubtitle>>? = lru[key]

    @Synchronized fun put(key: String, value: Pair<String, List<OnlineSubtitle>>) { lru[key] = value }

    @Synchronized fun remove(key: String) { lru.remove(key) }

    @Synchronized fun clear() { lru.clear() }
}
