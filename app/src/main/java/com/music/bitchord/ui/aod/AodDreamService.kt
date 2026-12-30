/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package com.music.bitchord.ui.aod

import android.service.dreams.DreamService
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.theme.BitChordTheme

/**
 * AOD mode as the system screen saver, ported from ArchiveTune without
 * its Hilt graph: where upstream binds its music service and feeds
 * AodPlayerScreen by hand, this hosts [AodModeHost] — which already reads
 * BitChord's playback state through its own media controller — in the
 * dream window. Picked under Android Settings > Display > Screen saver,
 * it is the charging/docked always-on screen; the customisation screen's
 * info row says so.
 *
 * The master switch gates it, as upstream: selected as the screen saver
 * but with AOD mode off, the dream finishes at once rather than showing
 * a screen the listener turned off. With nothing playing the host shows
 * its clock alone. Brightness is the player screen's own window handling
 * (it already knows a DreamService window when it sees one); the dream
 * itself is interactive, fullscreen and not screen-bright, as upstream.
 */
class AodDreamService :
    DreamService(),
    LifecycleOwner,
    SavedStateRegistryOwner,
    OnBackPressedDispatcherOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val backPressedDispatcher = OnBackPressedDispatcher { finish() }

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry
    override val onBackPressedDispatcher: OnBackPressedDispatcher get() = backPressedDispatcher

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        if (!AppSettings.aodModeEnabled.value) {
            finish()
            return
        }

        isInteractive = true
        isFullscreen = true
        isScreenBright = false

        val composeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@AodDreamService)
            setViewTreeSavedStateRegistryOwner(this@AodDreamService)
            setViewTreeOnBackPressedDispatcherOwner(this@AodDreamService)
            setContent {
                BitChordTheme(darkTheme = true, font = AppSettings.appFont.value) {
                    AodModeHost(onExit = { finish() })
                }
            }
        }
        setContentView(composeView)
    }

    override fun onDetachedFromWindow() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        super.onDetachedFromWindow()
    }

    override fun onDestroy() {
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }
}
