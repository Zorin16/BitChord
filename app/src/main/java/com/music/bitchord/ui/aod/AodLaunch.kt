/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package com.music.bitchord.ui.aod

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * ArchiveTune's `ACTION_AOD_MODE` entry point, adapted to BitChord's own
 * package and to the relay its other deep links use (see PlayerDeepLink):
 * the Quick Settings tile fires an intent at MainActivity, which is
 * `singleTask`, so the request has to survive both a cold start — where
 * the composition is not up yet when the intent is read — and a warm one,
 * where it arrives through `onNewIntent`. This object is the standing
 * request between the two; the composition spends it by showing AOD.
 *
 * Only the unlocked path comes through here. Over the keyguard the tile
 * opens [AodActivity] instead, so the library never stands over the lock.
 */
object AodLaunch {

    /** The tile's action on its MainActivity intent, as upstream names it. */
    const val ACTION_AOD_MODE = "com.zaynstark.bitchord.action.AOD_MODE"

    private val _pending = MutableStateFlow(false)

    /** Whether a request is outstanding. Cleared by [handled]. */
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    /** Reads an incoming intent, and reports whether it asked for AOD. */
    fun consume(intent: Intent?): Boolean {
        if (intent == null || intent.action != ACTION_AOD_MODE) return false
        // Spent on the intent itself as well: a singleTask activity keeps
        // the intent that launched it, and getIntent() returns the same one
        // after every configuration change — left in place, one tile tap
        // would reopen AOD every time the theme or font size changed.
        intent.action = Intent.ACTION_MAIN
        _pending.value = true
        return true
    }

    /** Called once AOD has actually been shown. */
    fun handled() {
        _pending.value = false
    }
}
