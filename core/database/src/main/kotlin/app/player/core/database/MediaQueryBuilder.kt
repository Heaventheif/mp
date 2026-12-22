package app.player.core.database

import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import app.player.core.model.Normalize
import app.player.core.model.SortField

object MediaQueryBuilder {

    private fun sortColumnOf(sort: SortField): String = when (sort) {
        SortField.NAME -> "sortKey"
        SortField.DATE -> "dateModifiedSec"
        SortField.SIZE -> "sizeBytes"
        SortField.DURATION -> "durationMs"
    }

    fun libraryQuery(
        type: Int,
        sort: SortField,
        asc: Boolean,
        query: String?,
        folder: String?,
        volume: String?
    ): SupportSQLiteQuery {
        val dir = if (asc) "ASC" else "DESC"
        val args = mutableListOf<Any>(type)
        val sb = StringBuilder("SELECT * FROM media WHERE type = ? AND available = 1")

        val q = query?.takeIf { it.isNotBlank() }
        if (q != null) {
            sb.append(" AND searchKey LIKE '%' || ? || '%' ESCAPE '\\'")
            args.add(Normalize.likeArg(q))
        }
        if (folder != null) {
            sb.append(" AND folderPath = ?")
            args.add(folder)
        }
        if (volume != null) {
            sb.append(" AND volume = ?")
            args.add(volume)
        }
        sb.append(" ORDER BY ")
        // Unknown/failed durations (0) always sort after known ones, in either direction.
        if (sort == SortField.DURATION) sb.append("(durationMs <= 0) ASC, ")
        sb.append(sortColumnOf(sort)).append(' ').append(dir)
            .append(", displayName COLLATE NOCASE ASC")
        return SimpleSQLiteQuery(sb.toString(), args.toTypedArray())
    }
}
