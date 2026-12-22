package app.player.core.android

import app.player.core.ConsentRequest

class AndroidConsentRequest(
    val sender: android.content.IntentSender
) : ConsentRequest

fun ConsentRequest.asIntentSender(): android.content.IntentSender? =
    (this as? AndroidConsentRequest)?.sender
