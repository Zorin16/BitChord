/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package com.music.bitchord.ui.aod

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.music.bitchord.MainActivity
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings

/**
 * The AOD Quick Settings tile, ported from ArchiveTune: a tap opens AOD
 * mode (it is not a toggle — leaving is AOD's own exit, back or touch-lock
 * unlock) and picking it is what turns the master switch on, as the player
 * menu entry does, so no settings visit stands between the tile and the
 * screen.
 *
 * Unlocked, that is upstream's route: an [AodLaunch.ACTION_AOD_MODE]
 * intent at MainActivity, which raises AOD over the app. Locked, the same
 * intent would park the whole library behind the keyguard until unlock —
 * and showing MainActivity over the lock would put the library over it —
 * so a locked tap opens [AodActivity], the lock-shell host, instead.
 */
class AodModeTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (!AppSettings.aodModeEnabled.value) {
            AppSettings.setAodModeEnabled(true)
        }
        val launchIntent =
            if (isLocked) {
                Intent(this, AodActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                    )
                }
            } else {
                Intent(this, MainActivity::class.java).apply {
                    action = AodLaunch.ACTION_AOD_MODE
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent =
                PendingIntent.getActivity(
                    this,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(launchIntent)
        }
    }

    private fun updateTile() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = getString(R.string.aod_mode)
            icon = Icon.createWithResource(this@AodModeTileService, R.drawable.ic_aod_bedtime)
            updateTile()
        }
    }
}
