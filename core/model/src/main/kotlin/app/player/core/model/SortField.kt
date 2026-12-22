package app.player.core.model

enum class SortField(val id: String) {
    NAME("name"),
    DATE("date"),
    SIZE("size"),
    DURATION("duration");

    companion object {

        fun fromId(id: String?): SortField? = entries.firstOrNull { it.id == id }
    }
}
