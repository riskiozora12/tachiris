package eu.kanade.tachiyomi.ui.deeplink

import android.app.Activity
import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import eu.kanade.tachiyomi.ui.main.MainActivity

/**
 * Allowlist for what an external deep-link intent may carry into [MainActivity].
 *
 * P16-401: the incoming intent must never be forwarded as-is. Android resolves
 * an activity from [Intent.getSelector] when one is set, ignoring the explicit
 * component, so mutating the sender's intent and re-starting it under our UID
 * let any app open our exported=false activities (WebView, Reader, extension
 * install, ...) with attacker-chosen extras. A fresh intent built only from
 * the action/extras below has no selector, ClipData, grant flags, package, or
 * categories to inherit.
 */
internal object DeepLinkForwarding {

    val allowedActions: Set<String> = setOf(
        Intent.ACTION_SEARCH,
        "com.google.android.gms.actions.SEARCH_ACTION",
        MainActivity.INTENT_SEARCH,
        Intent.ACTION_SEND,
        Intent.ACTION_APPLICATION_PREFERENCES,
    )

    /** String extras [MainActivity] actually reads for these actions. */
    val allowedStringExtras: Set<String> = setOf(
        SearchManager.QUERY,
        Intent.EXTRA_TEXT,
        MainActivity.INTENT_SEARCH_QUERY,
        MainActivity.INTENT_SEARCH_FILTER,
    )

    fun sanitizeAction(action: String?): String? = action?.takeIf { it in allowedActions }

    fun filterExtras(extras: Map<String, Any?>): Map<String, String> =
        extras.entries
            .filter { (key, value) -> key in allowedStringExtras && value is String }
            .associate { (key, value) -> key to value as String }
}

class DeepLinkActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val incomingExtras = mutableMapOf<String, Any?>()
        intent.extras?.let { bundle ->
            for (key in bundle.keySet()) {
                @Suppress("DEPRECATION")
                incomingExtras[key] = bundle.get(key)
            }
        }

        val forward = Intent(applicationContext, MainActivity::class.java).apply {
            action = DeepLinkForwarding.sanitizeAction(intent.action)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            DeepLinkForwarding.filterExtras(incomingExtras).forEach { (key, value) ->
                putExtra(key, value)
            }
        }
        startActivity(forward)
        finish()
    }
}
