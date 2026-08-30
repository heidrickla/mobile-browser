package dev.lewis.mobilebrowser.engine

import android.util.Log
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

private const val TAG = "AdBlocking"

/**
 * Blocking is layered, because the layers catch different things:
 *
 *  1. **Enhanced Tracking Protection** (built into Gecko). Network-level, backed
 *     by the Disconnect lists Firefox ships. Costs nothing to enable and stops
 *     the large majority of third-party trackers and ad servers. Also the only
 *     layer that survives with JavaScript disabled, since it works on requests.
 *
 *  2. **uBlock Origin** as a WebExtension. GeckoView runs real Firefox
 *     extensions, and uBO brings EasyList/EasyPrivacy plus cosmetic filtering —
 *     hiding the leftover holes ETP's network blocking leaves behind. Optional
 *     and installed on demand.
 *
 *  3. **Query-parameter stripping** on outgoing navigations, which kills the
 *     click-tracking identifiers that survive both of the above because they
 *     travel in first-party URLs.
 */
object AdBlocking {

    /** AMO's permalink to the current signed uBlock Origin build. */
    private const val UBLOCK_XPI =
        "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi"

    private const val UBLOCK_ID = "uBlock0@raymondhill.net"

    enum class Level {
        /** ETP standard: known trackers, cryptominers, fingerprinters. */
        STANDARD,

        /** ETP strict: adds social trackers and all third-party cookies. Breaks more sites. */
        STRICT,

        /** Nothing blocked. For the rare site that genuinely needs it. */
        OFF,
    }

    fun apply(runtime: GeckoRuntime, level: Level) {
        val cb = runtime.settings.contentBlocking
        when (level) {
            Level.OFF -> {
                cb.setAntiTracking(ContentBlocking.AntiTracking.NONE)
                cb.setCookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_ALL)
                cb.setStrictSocialTrackingProtection(false)
            }

            Level.STANDARD -> {
                cb.setAntiTracking(
                    ContentBlocking.AntiTracking.AD or
                        ContentBlocking.AntiTracking.ANALYTIC or
                        ContentBlocking.AntiTracking.SOCIAL or
                        ContentBlocking.AntiTracking.CRYPTOMINING or
                        ContentBlocking.AntiTracking.FINGERPRINTING,
                )
                cb.setCookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_NON_TRACKERS)
                cb.setStrictSocialTrackingProtection(true)
            }

            Level.STRICT -> {
                cb.setAntiTracking(ContentBlocking.AntiTracking.STRICT)
                cb.setCookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY)
                cb.setStrictSocialTrackingProtection(true)
                cb.setCookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_NONE)
            }
        }
    }

    /**
     * Installs uBlock Origin from AMO. GeckoView verifies Mozilla's signature and
     * persists the extension across launches, so this is a no-op after the first
     * successful run.
     */
    fun installUblockOrigin(
        runtime: GeckoRuntime,
        onResult: (success: Boolean, message: String) -> Unit,
    ) {
        val controller = runtime.webExtensionController

        // GeckoView asks the embedder to approve the install and its permission
        // set. With no PromptDelegate the install aborts on
        // "No listener for GeckoView:WebExtension:InstallPrompt" — the download
        // and manifest parse both succeed first, so it looks like a silent
        // no-op rather than a refusal.
        //
        // Granting is safe *here* only because the sole caller is the user
        // tapping "Add uBlock Origin", and the URL below is a hardcoded AMO
        // permalink. Adding an arbitrary-URL install path means showing the
        // requested permissions and letting the user decide, not widening this.
        controller.promptDelegate = object : WebExtensionController.PromptDelegate {
            override fun onInstallPromptRequest(
                extension: WebExtension,
                permissions: Array<out String>,
                origins: Array<out String>,
                dataCollectionPermissions: Array<out String>,
            ): GeckoResult<WebExtension.PermissionPromptResponse> {
                Log.i(
                    TAG,
                    "install prompt: ${extension.id} " +
                        "permissions=${permissions.joinToString()} " +
                        "origins=${origins.size}",
                )
                return GeckoResult.fromValue(
                    WebExtension.PermissionPromptResponse(
                        /* isPermissionsGranted = */ true,
                        /* isPrivateModeGranted = */ false,
                        /* isTechnicalAndInteractionDataGranted = */ false,
                    ),
                )
            }
        }
        controller.list().accept({ installed ->
            if (installed?.any { it.id == UBLOCK_ID } == true) {
                onResult(true, "uBlock Origin already installed")
                return@accept
            }
            controller.install(UBLOCK_XPI).accept(
                { ext: WebExtension? ->
                    onResult(true, "Installed ${ext?.metaData?.name ?: "uBlock Origin"}")
                },
                { error ->
                    Log.e(TAG, "uBlock Origin install failed", error)
                    onResult(false, error?.message ?: "Install failed")
                },
            )
        }, { error ->
            Log.e(TAG, "Could not list extensions", error)
            onResult(false, error?.message ?: "Could not list extensions")
        })
    }

    fun uninstallUblockOrigin(runtime: GeckoRuntime, onDone: () -> Unit = {}) {
        val controller = runtime.webExtensionController
        controller.list().accept { installed ->
            installed?.firstOrNull { it.id == UBLOCK_ID }?.let { ext ->
                controller.uninstall(ext).accept({ onDone() }, { onDone() })
            } ?: onDone()
        }
    }

    /**
     * Click-tracking parameters that identify you across a navigation. These ride
     * in first-party URLs, so neither ETP nor a filter list touches them — the
     * URL has to be rewritten before the load.
     */
    private val TRACKING_PARAMS = setOf(
        // Generic campaign tagging
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
        "utm_id", "utm_name", "utm_brand", "utm_social", "utm_social-type",
        // Platform click identifiers
        "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "twclid",
        "ttclid", "igshid", "yclid", "rdt_cid", "li_fat_id",
        // Mail and analytics vendors
        "mc_cid", "mc_eid", "mkt_tok", "_hsenc", "_hsmi", "hsCtaTracking",
        "vero_conv", "vero_id", "oly_anon_id", "oly_enc_id", "s_cid",
        // Publisher-internal referrer beacons
        "mod", "ito", "cmpid", "ncid", "sref", "smid", "ref_src", "ref_url",
        "at_medium", "at_campaign", "spm", "scm",
    )

    /**
     * Strips [TRACKING_PARAMS] from a URL, preserving everything else.
     * Returns null when nothing changed, so callers can skip a redundant load.
     */
    fun stripTrackingParams(url: String): String? {
        val uri = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return null
        if (uri.query.isNullOrEmpty()) return null

        val keep = uri.queryParameterNames.filter { it.lowercase() !in TRACKING_PARAMS }
        if (keep.size == uri.queryParameterNames.size) return null

        val builder = uri.buildUpon().clearQuery()
        for (name in keep) {
            for (value in uri.getQueryParameters(name)) {
                builder.appendQueryParameter(name, value)
            }
        }
        return builder.build().toString()
    }
}
