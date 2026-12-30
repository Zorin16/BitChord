package com.music.bitchord.ui.aod

import android.content.Context
import android.content.Intent
import android.util.Log
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.lockscreen.LockScreenAccess

/**
 * Screen-off autostart for AOD mode, driven by the playback service's
 * screen receiver — the same mechanism, and the same moment, as the lock
 * screen player (see LockScreenController). ArchiveTune registers its
 * receiver in its MainActivity, so its autostart only exists while the
 * activity does; the service outlives that, which is the point of an
 * always-on screen for music playing in the background.
 *
 * Precedence, when both features want the screen: the lock screen player
 * wins over the keyguard. It is the surface built for the lock — clock,
 * quick actions, swipe to the system lock — and two activities racing to
 * stand over the keyguard would fight. So with the lock screen player on
 * (and able to appear), AOD autostart stands down for that lock; AOD is
 * still one tile tap or player-menu row away. With the lock screen
 * player off, AOD autostart is the screen-off surface.
 *
 * The access gate is the lock screen player's too: this is an activity
 * started from the background the moment the screen goes off, which
 * Android 10 and later refuse without "Display over other apps" (and
 * MIUI/HyperOS refuse without their two switches besides). Settings
 * surfaces the missing access under AOD mode rather than the autostart
 * failing silently.
 */
internal object AodController {

    /**
     * The screen went off. [playing] is actual playback — a paused track
     * does not autostart AOD, whatever the lock screen player's
     * when-paused switch says: an always-on screen held lit for silence
     * is battery spent on nothing. The master switch (off by default)
     * gates the autostart switch (on by default), as upstream.
     */
    fun onScreenOff(context: Context, playing: Boolean) {
        if (!playing) return
        if (!AppSettings.aodModeEnabled.value || !AppSettings.aodAutoStartScreenOff.value) return
        if (AppSettings.lockScreenPlayer.value && LockScreenAccess.granted(context)) return
        if (!LockScreenAccess.granted(context)) return
        runCatching {
            context.startActivity(
                Intent(context, AodActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
            )
        }.onFailure { Log.d(TAG, "AOD autostart refused", it) }
    }

    private const val TAG = "AodMode"
}
