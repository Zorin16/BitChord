package com.music.bitchord.data.canvas

/**
 * Why a canvas source came back empty, in terms a person can act on.
 *
 * Morphe-style diagnostics: a greyed-out option must say why it is grey
 * (connect the account, nothing found, the search itself failed) instead of
 * leaving the listener to guess, and a failed search can be retried.
 */
enum class CanvasMissReason {
    /** The source needs an account/session that isn't connected. */
    NOT_CONNECTED,

    /** The saved session was refused; reconnecting is the fix. */
    TOKEN_REJECTED,

    /** The listener turned this source off in settings. */
    DISABLED,

    /** The search ran and this track simply has no clip there. */
    NOT_FOUND,

    /** The search itself failed (network, rate limit, provider error). */
    FAILED,

    /** The provider blocks this country (Yandex answers HTTP 451). */
    REGION_BLOCKED,
}

/** One source's answer: a clip, or the reason there isn't one. */
data class CanvasLookup(
    val artwork: CanvasArtwork? = null,
    val missReason: CanvasMissReason? = null,
) {
    companion object {
        fun hit(artwork: CanvasArtwork) = CanvasLookup(artwork = artwork)
        fun miss(reason: CanvasMissReason) = CanvasLookup(missReason = reason)
    }
}
