package app.player.data.prefs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointChangedTest {

    @Test
    fun `path change keeps the endpoint`() {
        assertFalse(OnlineSubServerStore.endpointChanged("https://a.example/x", "https://A.example:443/y"))
    }

    @Test
    fun `host or port change is a new endpoint`() {
        assertTrue(OnlineSubServerStore.endpointChanged("https://a.example", "https://b.example"))
        assertTrue(OnlineSubServerStore.endpointChanged("https://a.example", "https://a.example:8443"))
    }
}
