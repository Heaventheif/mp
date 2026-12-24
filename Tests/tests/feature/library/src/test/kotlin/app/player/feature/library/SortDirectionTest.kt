package app.player.feature.library

import app.player.core.model.SortField
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** U4: tapping the already-active sort field must flip the direction. */
class SortDirectionTest {

    @Test
    fun `tapping the active field toggles the direction`() {
        // nextSortDirection(current, tapped, asc) = if (current == tapped) !asc else asc
        assertFalse(nextSortDirection(SortField.NAME, SortField.NAME, asc = true))
        assertTrue(nextSortDirection(SortField.NAME, SortField.NAME, asc = false))
        assertTrue(nextSortDirection(SortField.DATE, SortField.DATE, asc = false))
    }

    @Test
    fun `switching to a different field keeps the current direction`() {
        assertTrue(nextSortDirection(SortField.NAME, SortField.DATE, asc = true))
        assertFalse(nextSortDirection(SortField.NAME, SortField.DATE, asc = false))
    }
}
