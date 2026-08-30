package dev.lewis.mobilebrowser.engine

import android.net.Uri

/**
 * What we allow a given origin to execute.
 *
 * This is the whole point of the browser: the user decides what runs, per site,
 * and that decision sticks. It is not a paywall feature — it is the same control
 * NoScript and Firefox's permissions UI expose, with a friendlier default.
 */
enum class JsPolicy {
    /** Scripts run normally. */
    ALLOW,

    /** No scripts at all. Fastest, and renders whatever the server sent as-is. */
    BLOCK,

    /**
     * Scripts run, but the injected cleanup pass reverts scroll locks and removes
     * fixed-position interstitials after load. Useful on sites that need JS to
     * render at all but then bury the result under a modal.
     */
    ALLOW_WITH_CLEANUP,
    ;

    val scriptsEnabled: Boolean get() = this != BLOCK

    companion object {
        val DEFAULT = ALLOW
    }
}

/**
 * Origin key used for policy lookups: `scheme://host[:port]`.
 *
 * Policies are keyed by registrable origin rather than full URL so that a choice
 * made on one article carries to the rest of the site.
 */
@JvmInline
value class Origin(val value: String) {
    override fun toString(): String = value

    companion object {
        fun from(url: String): Origin? {
            val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.lowercase() ?: return null
            val port = uri.port
            return Origin(if (port == -1) "$scheme://$host" else "$scheme://$host:$port")
        }
    }
}
