package com.music.bitchord.ui.aod

import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.theme.BitChordTheme

/**
 * AOD mode's lock shell: [AodModeHost] in a window of its own that stands
 * *over* the keyguard (`showWhenLocked`, `turnScreenOn`), never in place
 * of it — the same arrangement as the lock screen player's activity, and
 * for the same reason. ArchiveTune raises these flags on its MainActivity
 * instead; here that would put the whole library over the lock, one AOD
 * exit away from an unlocked app, so the always-on screen gets its own
 * task, out of Recents, and leaving it hands back to the system lock
 * screen with its PIN, pattern and fingerprint untouched.
 *
 * Reached two ways: the screen-off autostart ([AodController]) and a
 * Quick Settings tile tap while locked. Unlocked, AOD is the overlay
 * inside MainActivity it has always been; this activity is only the
 * over-the-keyguard host.
 */
class AodActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        // As upstream: the screen may lock again under the always-on
        // display rather than the display holding the lock off.
        window.addFlags(WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        window.setBackgroundDrawableResource(android.R.color.black)
        setContent {
            val appFont by AppSettings.appFont.collectAsStateWithLifecycle()
            BitChordTheme(darkTheme = true, font = appFont) {
                AodModeHost(onExit = ::finishQuietly)
            }
        }
    }

    private fun finishQuietly() {
        if (isFinishing || isDestroyed) return
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
