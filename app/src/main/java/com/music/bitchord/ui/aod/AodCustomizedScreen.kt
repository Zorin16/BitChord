/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package com.music.bitchord.ui.aod

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.settings.AodAccentStyle
import com.music.bitchord.data.settings.AodBackgroundStyle
import com.music.bitchord.data.settings.AodClockStyle
import com.music.bitchord.data.settings.AodContentPosition
import com.music.bitchord.data.settings.AodControlStyle
import com.music.bitchord.data.settings.AodTextAlignment
import com.music.bitchord.data.settings.AodThumbnailShape
import com.music.bitchord.data.settings.AodUnlockMethod
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.PlaybackPosition
import com.music.bitchord.ui.components.IosSwitch
import com.music.bitchord.ui.components.rememberRemoteArtworkUrl
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.screens.GROUP_INSET
import com.music.bitchord.ui.screens.GroupShape
import com.music.bitchord.ui.screens.ICON_GAP
import com.music.bitchord.ui.screens.ICON_SIZE
import com.music.bitchord.ui.screens.ROW_INSET
import com.music.bitchord.ui.screens.RowDivider
import com.music.bitchord.ui.screens.SettingsGroup
import com.music.bitchord.ui.screens.SettingsPageTitle
import com.music.bitchord.ui.screens.SettingsRow
import com.music.bitchord.ui.screens.TEXT_INSET
import kotlin.math.roundToInt

/**
 * ArchiveTune's AOD customisation screen, in BitChord's settings dress: the
 * same live preview over the same groups of preferences, but drawn with the
 * inset cards, rows and switches every other Settings page here uses, and
 * reading and writing [AppSettings]' `aod*` flows where ArchiveTune read its
 * DataStore keys.
 *
 * Two preferences ArchiveTune's screen never exposed are here because the
 * player honours them and a setting nobody can reach is a setting nobody can
 * undo: the unlock method (Smart Lock) and the auto-dimming delay (Security
 * & Power). The thumbnail corner radius, which ArchiveTune took from its
 * general appearance preference, is an AOD preference of its own here, with
 * its slider under Scale and spacing.
 *
 * The preview is the song that is playing, handed in by the caller — this
 * page opens no media controller of its own — falling back to ArchiveTune's
 * sample track when nothing is. [position] is read only inside the preview's
 * progress bar, so the playhead's twice-a-second tick recomposes that bar
 * and nothing else on the page.
 */
@Immutable
private data class AodPreviewSettings(
    val thumbnailShape: AodThumbnailShape,
    val thumbnailSize: Float,
    val thumbnailShapeRotation: Int,
    val thumbnailCornerRadius: Float,
    val showThumbnail: Boolean,
    val showArtist: Boolean,
    val showAlbum: Boolean,
    val showProgress: Boolean,
    val showTimeLabels: Boolean,
    val showControls: Boolean,
    val showExitButton: Boolean,
    val artworkGlow: Boolean,
    val backgroundStyle: AodBackgroundStyle,
    val accentStyle: AodAccentStyle,
    val contentPosition: AodContentPosition,
    val textAlignment: AodTextAlignment,
    val controlStyle: AodControlStyle,
    val controlSize: Float,
    val horizontalPadding: Float,
    val verticalSpacing: Float,
    val titleMaxLines: Int,
    val ambientIntensity: Float,
)

@Composable
fun AodCustomizedScreen(
    contentPadding: PaddingValues,
    song: Song?,
    position: PlaybackPosition?,
    durationMs: Long,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val aodModeEnabled by AppSettings.aodModeEnabled.collectAsStateWithLifecycle()
    val thumbnailShape by AppSettings.aodThumbnailShape.collectAsStateWithLifecycle()
    val thumbnailSize by AppSettings.aodThumbnailSize.collectAsStateWithLifecycle()
    val thumbnailShapeRotation by AppSettings.aodThumbnailShapeRotation.collectAsStateWithLifecycle()
    val thumbnailCornerRadius by AppSettings.aodThumbnailCornerRadius.collectAsStateWithLifecycle()
    val showThumbnail by AppSettings.aodShowThumbnail.collectAsStateWithLifecycle()
    val showArtist by AppSettings.aodShowArtist.collectAsStateWithLifecycle()
    val showAlbum by AppSettings.aodShowAlbum.collectAsStateWithLifecycle()
    val showProgress by AppSettings.aodShowProgress.collectAsStateWithLifecycle()
    val showTimeLabels by AppSettings.aodShowTimeLabels.collectAsStateWithLifecycle()
    val showControls by AppSettings.aodShowControls.collectAsStateWithLifecycle()
    val showExitButton by AppSettings.aodShowExitButton.collectAsStateWithLifecycle()
    val artworkGlow by AppSettings.aodArtworkGlow.collectAsStateWithLifecycle()
    val backgroundStyle by AppSettings.aodBackgroundStyle.collectAsStateWithLifecycle()
    val accentStyle by AppSettings.aodAccentStyle.collectAsStateWithLifecycle()
    val contentPosition by AppSettings.aodContentPosition.collectAsStateWithLifecycle()
    val textAlignment by AppSettings.aodTextAlignment.collectAsStateWithLifecycle()
    val controlStyle by AppSettings.aodControlStyle.collectAsStateWithLifecycle()
    val controlSize by AppSettings.aodControlSize.collectAsStateWithLifecycle()
    val horizontalPadding by AppSettings.aodHorizontalPadding.collectAsStateWithLifecycle()
    val verticalSpacing by AppSettings.aodVerticalSpacing.collectAsStateWithLifecycle()
    val titleMaxLines by AppSettings.aodTitleMaxLines.collectAsStateWithLifecycle()
    val ambientIntensity by AppSettings.aodAmbientIntensity.collectAsStateWithLifecycle()

    val touchLockEnabled by AppSettings.aodTouchLockEnabled.collectAsStateWithLifecycle()
    val unlockMethod by AppSettings.aodUnlockMethod.collectAsStateWithLifecycle()
    val showClock by AppSettings.aodShowClock.collectAsStateWithLifecycle()
    val showLyricTicker by AppSettings.aodShowLyricTicker.collectAsStateWithLifecycle()
    val clockStyle by AppSettings.aodClockStyle.collectAsStateWithLifecycle()
    val showBattery by AppSettings.aodShowBattery.collectAsStateWithLifecycle()
    val pixelShiftEnabled by AppSettings.aodPixelShiftEnabled.collectAsStateWithLifecycle()
    val autoDimming by AppSettings.aodAutoDimming.collectAsStateWithLifecycle()
    val autoDimTimeout by AppSettings.aodAutoDimTimeout.collectAsStateWithLifecycle()
    val gesturesEnabled by AppSettings.aodGesturesEnabled.collectAsStateWithLifecycle()
    val shakeToUnlock by AppSettings.aodShakeToUnlock.collectAsStateWithLifecycle()
    val autoLockEnabled by AppSettings.aodAutoLockEnabled.collectAsStateWithLifecycle()
    val autoLockTimeout by AppSettings.aodAutoLockTimeout.collectAsStateWithLifecycle()
    val marqueeTitles by AppSettings.aodMarqueeTitles.collectAsStateWithLifecycle()
    val minimalLockedState by AppSettings.aodMinimalLockedState.collectAsStateWithLifecycle()
    val trueAmbientMode by AppSettings.aodTrueAmbientMode.collectAsStateWithLifecycle()
    val autoStartScreenOff by AppSettings.aodAutoStartScreenOff.collectAsStateWithLifecycle()
    val proximityBlackout by AppSettings.aodProximityBlackout.collectAsStateWithLifecycle()
    val aodBrightness by AppSettings.aodBrightness.collectAsStateWithLifecycle()

    val previewSettings =
        remember(
            thumbnailShape,
            thumbnailSize,
            thumbnailShapeRotation,
            thumbnailCornerRadius,
            showThumbnail,
            showArtist,
            showAlbum,
            showProgress,
            showTimeLabels,
            showControls,
            showExitButton,
            artworkGlow,
            backgroundStyle,
            accentStyle,
            contentPosition,
            textAlignment,
            controlStyle,
            controlSize,
            horizontalPadding,
            verticalSpacing,
            titleMaxLines,
            ambientIntensity,
        ) {
            AodPreviewSettings(
                thumbnailShape = thumbnailShape,
                thumbnailSize = thumbnailSize,
                thumbnailShapeRotation = thumbnailShapeRotation,
                thumbnailCornerRadius = thumbnailCornerRadius,
                showThumbnail = showThumbnail,
                showArtist = showArtist,
                showAlbum = showAlbum,
                showProgress = showProgress,
                showTimeLabels = showTimeLabels,
                showControls = showControls,
                showExitButton = showExitButton,
                artworkGlow = artworkGlow,
                backgroundStyle = backgroundStyle,
                accentStyle = accentStyle,
                contentPosition = contentPosition,
                textAlignment = textAlignment,
                controlStyle = controlStyle,
                controlSize = controlSize,
                horizontalPadding = horizontalPadding,
                verticalSpacing = verticalSpacing,
                titleMaxLines = titleMaxLines,
                ambientIntensity = ambientIntensity,
            )
        }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.aod_customize_title))

        AodPreviewCard(
            settings = previewSettings,
            song = song,
            position = position,
            durationMs = durationMs,
            isPlaying = isPlaying,
            modifier = Modifier.padding(horizontal = GROUP_INSET),
        )

        SettingsGroup {
            AodSwitchRow(
                icon = SfIcons.SleepTimer,
                title = stringResource(R.string.aod_customize_mode_enabled),
                subtitle = stringResource(R.string.aod_customize_mode_enabled_desc),
                checked = aodModeEnabled,
                onCheckedChange = AppSettings::setAodModeEnabled,
            )
        }

        SettingsGroup(header = stringResource(R.string.aod_customize_visibility)) {
            AodSwitchRow(
                icon = SfIcons.Album,
                title = stringResource(R.string.aod_customize_show_thumbnail),
                checked = showThumbnail,
                onCheckedChange = AppSettings::setAodShowThumbnail,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.Artist,
                title = stringResource(R.string.aod_customize_show_artist),
                checked = showArtist,
                onCheckedChange = AppSettings::setAodShowArtist,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.Album,
                title = stringResource(R.string.aod_customize_show_album),
                checked = showAlbum,
                onCheckedChange = AppSettings::setAodShowAlbum,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.Sliders,
                title = stringResource(R.string.aod_customize_show_progress),
                checked = showProgress,
                onCheckedChange = AppSettings::setAodShowProgress,
            )
            AnimatedVisibility(
                visible = showProgress,
                enter = expandVertically(tween(220)) + fadeIn(tween(220)),
                exit = shrinkVertically(tween(220)) + fadeOut(tween(160)),
            ) {
                Column {
                    RowDivider()
                    AodSwitchRow(
                        icon = SfIcons.Clock,
                        title = stringResource(R.string.aod_customize_show_time_labels),
                        checked = showTimeLabels,
                        onCheckedChange = AppSettings::setAodShowTimeLabels,
                    )
                }
            }
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.PlayCircle,
                title = stringResource(R.string.aod_customize_show_controls),
                checked = showControls,
                onCheckedChange = AppSettings::setAodShowControls,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.Close,
                title = stringResource(R.string.aod_customize_show_exit_button),
                checked = showExitButton,
                onCheckedChange = AppSettings::setAodShowExitButton,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.MusicNote,
                title = stringResource(R.string.aod_customize_show_lyric_ticker),
                checked = showLyricTicker,
                onCheckedChange = AppSettings::setAodShowLyricTicker,
            )
        }

        AodShapePicker(
            selectedShape = thumbnailShape,
            cornerRadius = thumbnailCornerRadius,
            shapeRotation = thumbnailShapeRotation,
            onShapeSelected = AppSettings::setAodThumbnailShape,
            modifier = Modifier.padding(start = GROUP_INSET, end = GROUP_INSET, top = 26.dp),
        )

        SettingsGroup(header = stringResource(R.string.aod_customize_layout)) {
            AodEnumRow(
                icon = SfIcons.Clock,
                title = stringResource(R.string.aod_customize_clock_style),
                selected = clockStyle,
                options = AodClockStyle.entries,
                label = { it.label() },
                onSelect = AppSettings::setAodClockStyle,
            )
            RowDivider()
            AodEnumRow(
                icon = SfIcons.Gradient,
                title = stringResource(R.string.aod_customize_background_style),
                selected = backgroundStyle,
                options = AodBackgroundStyle.entries,
                label = { it.label() },
                onSelect = AppSettings::setAodBackgroundStyle,
            )
            RowDivider()
            AodEnumRow(
                icon = SfIcons.Appearance,
                title = stringResource(R.string.aod_customize_accent_style),
                selected = accentStyle,
                options = AodAccentStyle.entries,
                label = { it.label() },
                onSelect = AppSettings::setAodAccentStyle,
            )
            RowDivider()
            AodEnumRow(
                icon = SfIcons.Notes,
                title = stringResource(R.string.aod_customize_content_position),
                selected = contentPosition,
                options = AodContentPosition.entries,
                label = { it.label() },
                onSelect = AppSettings::setAodContentPosition,
            )
            RowDivider()
            AodEnumRow(
                icon = SfIcons.Font,
                title = stringResource(R.string.aod_customize_text_alignment),
                selected = textAlignment,
                options = AodTextAlignment.entries,
                label = { it.label() },
                onSelect = AppSettings::setAodTextAlignment,
            )
            RowDivider()
            AodSliderRow(
                icon = SfIcons.Font,
                title = stringResource(R.string.aod_customize_title_max_lines),
                valueLabel = titleMaxLines.toString(),
                value = titleMaxLines.toFloat(),
                valueRange = 1f..3f,
                steps = 1,
                onValueChange = { AppSettings.setAodTitleMaxLines(it.roundToInt()) },
            )
        }

        SettingsGroup(header = stringResource(R.string.aod_customize_scale_and_spacing)) {
            AodSliderRow(
                icon = SfIcons.Album,
                title = stringResource(R.string.aod_customize_thumbnail_size),
                valueLabel = stringResource(R.string.aod_customize_dp_value, thumbnailSize.roundToInt()),
                value = thumbnailSize,
                valueRange = 160f..340f,
                steps = 35,
                onValueChange = AppSettings::setAodThumbnailSize,
            )
            RowDivider()
            AodSliderRow(
                icon = SfIcons.Album,
                title = stringResource(R.string.aod_customize_thumbnail_corner_radius),
                valueLabel = stringResource(R.string.aod_customize_dp_value, thumbnailCornerRadius.roundToInt()),
                value = thumbnailCornerRadius,
                valueRange = 0f..45f,
                steps = 44,
                onValueChange = AppSettings::setAodThumbnailCornerRadius,
            )
            RowDivider()
            AodSliderRow(
                icon = SfIcons.Revert,
                title = stringResource(R.string.aod_customize_shape_rotation),
                valueLabel = stringResource(R.string.aod_customize_degree_value, thumbnailShapeRotation),
                value = thumbnailShapeRotation.toFloat(),
                valueRange = 0f..315f,
                steps = 7,
                onValueChange = { AppSettings.setAodThumbnailShapeRotation(it.roundToInt()) },
            )
            RowDivider()
            AodSliderRow(
                icon = SfIcons.Notes,
                title = stringResource(R.string.aod_customize_horizontal_padding),
                valueLabel = stringResource(R.string.aod_customize_dp_value, horizontalPadding.roundToInt()),
                value = horizontalPadding,
                valueRange = 16f..72f,
                steps = 13,
                onValueChange = AppSettings::setAodHorizontalPadding,
            )
            RowDivider()
            AodSliderRow(
                icon = SfIcons.DragHandle,
                title = stringResource(R.string.aod_customize_vertical_spacing),
                valueLabel = stringResource(R.string.aod_customize_dp_value, verticalSpacing.roundToInt()),
                value = verticalSpacing,
                valueRange = 8f..36f,
                steps = 13,
                onValueChange = AppSettings::setAodVerticalSpacing,
            )
            RowDivider()
            AodSliderRow(
                icon = SfIcons.BlurOn,
                title = stringResource(R.string.aod_customize_ambient_intensity),
                valueLabel = stringResource(
                    R.string.aod_customize_percent_value,
                    (ambientIntensity * 100f).roundToInt(),
                ),
                value = ambientIntensity,
                valueRange = 0f..1f,
                steps = 20,
                onValueChange = AppSettings::setAodAmbientIntensity,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.AutoAwesome,
                title = stringResource(R.string.aod_customize_artwork_glow),
                checked = artworkGlow,
                onCheckedChange = AppSettings::setAodArtworkGlow,
            )
        }

        SettingsGroup(header = stringResource(R.string.aod_customize_controls)) {
            AodEnumRow(
                icon = SfIcons.PlayCircle,
                title = stringResource(R.string.aod_customize_control_style),
                selected = controlStyle,
                options = AodControlStyle.entries,
                label = { it.label() },
                enabled = showControls,
                onSelect = AppSettings::setAodControlStyle,
            )
            RowDivider()
            AodSliderRow(
                icon = SfIcons.PlayCircle,
                title = stringResource(R.string.aod_customize_control_size),
                valueLabel = stringResource(R.string.aod_customize_dp_value, controlSize.roundToInt()),
                value = controlSize,
                valueRange = 52f..84f,
                steps = 15,
                enabled = showControls,
                onValueChange = AppSettings::setAodControlSize,
            )
        }

        SettingsGroup(header = stringResource(R.string.aod_customize_security_power)) {
            AodSwitchRow(
                icon = SfIcons.AutoAwesome,
                title = stringResource(R.string.aod_customize_true_ambient_mode),
                subtitle = stringResource(R.string.aod_customize_true_ambient_mode_desc),
                checked = trueAmbientMode,
                onCheckedChange = AppSettings::setAodTrueAmbientMode,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.BlurOn,
                title = stringResource(R.string.aod_customize_auto_start_screen_off),
                subtitle = stringResource(R.string.aod_customize_auto_start_screen_off_desc),
                checked = autoStartScreenOff,
                onCheckedChange = AppSettings::setAodAutoStartScreenOff,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.Clock,
                title = stringResource(R.string.aod_customize_proximity_blackout),
                subtitle = stringResource(R.string.aod_customize_proximity_blackout_desc),
                checked = proximityBlackout,
                onCheckedChange = AppSettings::setAodProximityBlackout,
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.Info,
                title = stringResource(R.string.aod_customize_screensaver_info_title),
                subtitle = stringResource(R.string.aod_customize_screensaver_info_desc),
            )
            RowDivider()
            AodSliderRow(
                icon = SfIcons.Brightness,
                title = stringResource(R.string.aod_customize_ambient_brightness),
                valueLabel = stringResource(
                    R.string.aod_customize_percent_value,
                    (aodBrightness * 100f).roundToInt(),
                ),
                value = (aodBrightness * 100f).coerceIn(1f, 30f),
                valueRange = 1f..30f,
                steps = 28,
                onValueChange = { AppSettings.setAodBrightness(it / 100f) },
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.Lock,
                title = stringResource(R.string.aod_customize_touch_lock),
                subtitle = stringResource(R.string.aod_customize_touch_lock_desc),
                checked = touchLockEnabled,
                onCheckedChange = AppSettings::setAodTouchLockEnabled,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.Clock,
                title = stringResource(R.string.aod_customize_show_clock),
                checked = showClock,
                onCheckedChange = AppSettings::setAodShowClock,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.Brightness,
                title = stringResource(R.string.aod_customize_show_battery),
                checked = showBattery,
                onCheckedChange = AppSettings::setAodShowBattery,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.AutoAwesome,
                title = stringResource(R.string.aod_customize_pixel_shift),
                subtitle = stringResource(R.string.aod_customize_pixel_shift_desc),
                checked = pixelShiftEnabled,
                onCheckedChange = AppSettings::setAodPixelShiftEnabled,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.BlurOn,
                title = stringResource(R.string.aod_customize_auto_dimming),
                subtitle = stringResource(R.string.aod_customize_auto_dimming_desc),
                checked = autoDimming,
                onCheckedChange = AppSettings::setAodAutoDimming,
            )
            AnimatedVisibility(
                visible = autoDimming,
                enter = expandVertically(tween(220)) + fadeIn(tween(220)),
                exit = shrinkVertically(tween(220)) + fadeOut(tween(160)),
            ) {
                Column {
                    RowDivider()
                    AodSliderRow(
                        icon = SfIcons.Clock,
                        title = stringResource(R.string.aod_customize_auto_dim_timeout),
                        valueLabel = stringResource(
                            R.string.aod_customize_auto_lock_delay_value,
                            autoDimTimeout,
                        ),
                        value = autoDimTimeout.toFloat(),
                        valueRange = 3f..30f,
                        steps = 26,
                        onValueChange = { AppSettings.setAodAutoDimTimeout(it.roundToInt()) },
                    )
                }
            }
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.SmartButton,
                title = stringResource(R.string.aod_customize_gestures),
                subtitle = stringResource(R.string.aod_customize_gestures_desc),
                checked = gesturesEnabled,
                onCheckedChange = AppSettings::setAodGesturesEnabled,
            )
        }

        SettingsGroup(header = stringResource(R.string.aod_customize_smart_lock)) {
            AodEnumRow(
                icon = SfIcons.Lock,
                title = stringResource(R.string.aod_customize_unlock_method),
                selected = unlockMethod,
                options = AodUnlockMethod.entries,
                label = { it.label() },
                enabled = touchLockEnabled,
                onSelect = AppSettings::setAodUnlockMethod,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.AutoAwesome,
                title = stringResource(R.string.aod_customize_shake_to_unlock),
                subtitle = stringResource(R.string.aod_customize_shake_to_unlock_desc),
                checked = shakeToUnlock,
                enabled = touchLockEnabled,
                onCheckedChange = AppSettings::setAodShakeToUnlock,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.Clock,
                title = stringResource(R.string.aod_customize_auto_lock),
                subtitle = stringResource(R.string.aod_customize_auto_lock_desc),
                checked = autoLockEnabled,
                enabled = touchLockEnabled,
                onCheckedChange = AppSettings::setAodAutoLockEnabled,
            )
            AnimatedVisibility(
                visible = autoLockEnabled && touchLockEnabled,
                enter = expandVertically(tween(220)) + fadeIn(tween(220)),
                exit = shrinkVertically(tween(220)) + fadeOut(tween(160)),
            ) {
                Column {
                    RowDivider()
                    AodSliderRow(
                        icon = SfIcons.Clock,
                        title = stringResource(R.string.aod_customize_auto_lock_delay),
                        valueLabel = stringResource(
                            R.string.aod_customize_auto_lock_delay_value,
                            autoLockTimeout,
                        ),
                        value = autoLockTimeout.toFloat(),
                        valueRange = 3f..120f,
                        steps = 23,
                        onValueChange = { AppSettings.setAodAutoLockTimeout(it.roundToInt()) },
                    )
                }
            }
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.DragHandle,
                title = stringResource(R.string.aod_customize_marquee_titles),
                subtitle = stringResource(R.string.aod_customize_marquee_titles_desc),
                checked = marqueeTitles,
                onCheckedChange = AppSettings::setAodMarqueeTitles,
            )
            RowDivider()
            AodSwitchRow(
                icon = SfIcons.BlurOn,
                title = stringResource(R.string.aod_customize_minimal_locked_view),
                subtitle = stringResource(R.string.aod_customize_minimal_locked_view_desc),
                checked = minimalLockedState,
                enabled = touchLockEnabled,
                onCheckedChange = AppSettings::setAodMinimalLockedState,
            )
        }

        Spacer(Modifier.height(32.dp))
    }
}

/** A switch in the shape every Settings page here gives one. */
@Composable
private fun AodSwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    SettingsRow(
        icon = icon,
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        trailing = {
            IosSwitch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                enabled = enabled,
            )
        },
        onClick = { if (enabled) onCheckedChange(!checked) },
    )
}

/**
 * One of a handful of choices, where ArchiveTune opened a list dialog: the
 * row says what is in force and unfolds its options under itself, ticked,
 * rather than sending the reader to a page of their own for seven words.
 */
@Composable
private fun <T> AodEnumRow(
    icon: ImageVector,
    title: String,
    selected: T,
    options: List<T>,
    label: @Composable (T) -> String,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(false) }
    SettingsRow(
        icon = icon,
        title = title,
        value = label(selected),
        enabled = enabled,
        onClick = { if (enabled) expanded = !expanded },
    )
    AnimatedVisibility(
        visible = expanded && enabled,
        enter = expandVertically(tween(240)) + fadeIn(tween(240)),
        exit = shrinkVertically(tween(240)) + fadeOut(tween(160)),
    ) {
        Column(Modifier.padding(bottom = 8.dp)) {
            options.forEach { option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onSelect(option)
                            expanded = false
                        }
                        .heightIn(min = 44.dp)
                        .padding(start = TEXT_INSET, end = ROW_INSET, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = label(option),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (option == selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onBackground
                        },
                        modifier = Modifier.weight(1f),
                    )
                    AnimatedVisibility(
                        visible = option == selected,
                        enter = fadeIn(tween(160)),
                        exit = fadeOut(tween(120)),
                    ) {
                        Icon(
                            SfIcons.Check,
                            contentDescription = stringResource(R.string.selected),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * A continuous setting, label and value over its track — [com.music.bitchord
 * .ui.screens.SliderRow]'s shape, with the enabled state that one lacks.
 * The value is written as the thumb moves, so the preview above follows the
 * drag instead of jumping on release.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AodSliderRow(
    icon: ImageVector,
    title: String,
    valueLabel: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean = true,
    onValueChange: (Float) -> Unit,
) {
    val colors = SliderDefaults.colors(
        thumbColor = MaterialTheme.colorScheme.primary,
        activeTrackColor = MaterialTheme.colorScheme.primary,
        inactiveTrackColor = MaterialTheme.colorScheme.outline,
        disabledThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
        disabledActiveTrackColor = MaterialTheme.colorScheme.onSurfaceVariant,
        disabledInactiveTrackColor = MaterialTheme.colorScheme.outline,
    )
    Column(
        Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .padding(start = ROW_INSET, end = ROW_INSET, top = 12.dp, bottom = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(ICON_SIZE),
            )
            Spacer(Modifier.width(ICON_GAP))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            colors = colors,
            // Bare track, as on the other Settings sliders: the value is
            // already spelled out on the line above.
            track = { state ->
                SliderDefaults.Track(
                    sliderState = state,
                    colors = colors,
                    drawStopIndicator = null,
                    drawTick = { _, _ -> },
                )
            },
            modifier = Modifier.padding(start = ICON_SIZE + ICON_GAP),
        )
    }
}

@Composable
private fun AodPreviewCard(
    settings: AodPreviewSettings,
    song: Song?,
    position: PlaybackPosition?,
    durationMs: Long,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val accentColor =
        when (settings.accentStyle) {
            AodAccentStyle.MONOCHROME -> Color.White
            AodAccentStyle.THEME -> MaterialTheme.colorScheme.primary
        }
    val supportsArtworkGlowShadow = settings.thumbnailShape.supportsArtworkGlowShadow()
    val thumbnailShape =
        settings.thumbnailShape.toComposeShape(
            cornerRadius = settings.thumbnailCornerRadius,
            startAngle = settings.thumbnailShapeRotation,
        )
    val textAlign = settings.textAlignment.toTextAlign()
    val horizontalAlignment = settings.textAlignment.toHorizontalAlignment()
    val contentAlignment = settings.contentPosition.toBoxAlignment()
    // Eased, so a slider's steps glide the preview rather than snapping it.
    val previewArtworkSize by animateDpAsState(
        targetValue = (settings.thumbnailSize * 0.46f).coerceIn(82f, 156f).dp,
        animationSpec = tween(180),
        label = "aodPreviewArtworkSize",
    )
    val previewControlSize by animateDpAsState(
        targetValue = (settings.controlSize * 0.58f).coerceIn(30f, 50f).dp,
        animationSpec = tween(180),
        label = "aodPreviewControlSize",
    )
    val previewHorizontalPadding by animateDpAsState(
        targetValue = (settings.horizontalPadding * 0.55f).coerceIn(12f, 36f).dp,
        animationSpec = tween(180),
        label = "aodPreviewHorizontalPadding",
    )
    val previewSpacing by animateDpAsState(
        targetValue = (settings.verticalSpacing * 0.48f).coerceIn(6f, 18f).dp,
        animationSpec = tween(180),
        label = "aodPreviewSpacing",
    )
    val artworkUrl = rememberRemoteArtworkUrl(song).artworkAt(544)
    val title = song?.title ?: stringResource(R.string.aod_customize_sample_title)
    val artist = song?.artist ?: stringResource(R.string.aod_customize_sample_artist)
    val album = song?.albumName ?: if (song == null) {
        stringResource(R.string.aod_customize_sample_album)
    } else {
        null
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(GroupShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.aod_customize_preview),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .aspectRatio(0.64f)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .aodPreviewBackground(
                        style = settings.backgroundStyle,
                        accentColor = accentColor,
                        ambientIntensity = settings.ambientIntensity,
                    ).border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = 0.12f),
                        shape = MaterialTheme.shapes.extraLarge,
                    ),
        ) {
            if (settings.showExitButton) {
                Icon(
                    painter = painterResource(R.drawable.ic_aod_close),
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(16.dp)
                            .size(20.dp),
                )
            }

            Column(
                horizontalAlignment = horizontalAlignment,
                verticalArrangement = Arrangement.spacedBy(previewSpacing),
                modifier =
                    Modifier
                        .align(contentAlignment)
                        .fillMaxWidth()
                        .padding(horizontal = previewHorizontalPadding)
                        .padding(vertical = 28.dp),
            ) {
                if (settings.showThumbnail) {
                    PreviewArtwork(
                        shape = thumbnailShape,
                        accentColor = accentColor,
                        artworkUrl = artworkUrl,
                        showGlow = settings.artworkGlow && supportsArtworkGlowShadow,
                        modifier =
                            Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(previewArtworkSize),
                    )
                }

                Column(
                    horizontalAlignment = horizontalAlignment,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = settings.titleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = textAlign,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (settings.showArtist) {
                        Text(
                            text = artist,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.68f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = textAlign,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (settings.showAlbum && !album.isNullOrBlank()) {
                        Text(
                            text = album,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.52f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = textAlign,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (settings.showProgress) {
                    PreviewProgress(
                        accentColor = accentColor,
                        showTimeLabels = settings.showTimeLabels,
                        position = position.takeIf { song != null },
                        durationMs = durationMs,
                    )
                }

                if (settings.showControls) {
                    PreviewControls(
                        accentColor = accentColor,
                        controlStyle = settings.controlStyle,
                        controlSize = previewControlSize,
                        isPlaying = isPlaying && song != null,
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewArtwork(
    shape: Shape,
    accentColor: Color,
    artworkUrl: String?,
    showGlow: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .then(
                    if (showGlow) {
                        Modifier.shadow(24.dp, shape = shape, clip = false, ambientColor = accentColor, spotColor = accentColor)
                    } else {
                        Modifier
                    },
                ).clip(shape)
                .background(
                    Brush.linearGradient(
                        colors =
                            listOf(
                                accentColor.copy(alpha = 0.92f),
                                Color(0xFF141414),
                            ),
                    ),
                ),
    ) {
        if (artworkUrl != null) {
            AsyncImage(
                model = artworkUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = SfIcons.MusicNote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.78f),
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .size(42.dp),
            )
        }
    }
}

@Composable
private fun PreviewProgress(
    accentColor: Color,
    showTimeLabels: Boolean,
    position: PlaybackPosition?,
    durationMs: Long,
) {
    // The one read of the playhead on this page; see the screen's own note.
    val positionMs = position?.positionMs ?: 0L
    val live = position != null && durationMs > 0L
    val fraction = if (live) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0.46f
    }
    val animatedFraction by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(300),
        label = "aodPreviewProgress",
    )
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(Color.White.copy(alpha = 0.22f)),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth(animatedFraction)
                        .height(4.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(accentColor),
            )
        }
        if (showTimeLabels) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (live) {
                        formatPreviewTime(positionMs)
                    } else {
                        stringResource(R.string.aod_customize_sample_elapsed)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.62f),
                )
                Text(
                    text = if (live) {
                        formatPreviewTime(durationMs)
                    } else {
                        stringResource(R.string.aod_customize_sample_duration)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.62f),
                )
            }
        }
    }
}

private fun formatPreviewTime(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

@Composable
private fun PreviewControls(
    accentColor: Color,
    controlStyle: AodControlStyle,
    controlSize: Dp,
    isPlaying: Boolean,
) {
    val centerContainer =
        when (controlStyle) {
            AodControlStyle.FILLED -> Color.White
            AodControlStyle.TONAL -> accentColor.copy(alpha = 0.22f)
            AodControlStyle.MINIMAL -> Color.Transparent
        }
    val centerContent =
        when (controlStyle) {
            AodControlStyle.FILLED -> Color.Black

            AodControlStyle.TONAL,
            AodControlStyle.MINIMAL,
            -> Color.White
        }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PreviewControlIcon(
            iconRes = R.drawable.ic_aod_skip_previous,
            size = controlSize * 0.78f,
            containerColor = Color.Transparent,
            contentColor = Color.White.copy(alpha = 0.82f),
        )
        PreviewControlIcon(
            iconRes = if (isPlaying) R.drawable.ic_aod_pause else R.drawable.ic_aod_play,
            size = controlSize,
            containerColor = centerContainer,
            contentColor = centerContent,
            borderColor = if (controlStyle == AodControlStyle.MINIMAL) Color.White.copy(alpha = 0.32f) else Color.Transparent,
        )
        PreviewControlIcon(
            iconRes = R.drawable.ic_aod_skip_next,
            size = controlSize * 0.78f,
            containerColor = Color.Transparent,
            contentColor = Color.White.copy(alpha = 0.82f),
        )
    }
}

@Composable
private fun PreviewControlIcon(
    iconRes: Int,
    size: Dp,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color = Color.Transparent,
) {
    Box(
        modifier =
            Modifier
                .size(size)
                .clip(MaterialTheme.shapes.extraLarge)
                .background(containerColor)
                .border(1.dp, borderColor, MaterialTheme.shapes.extraLarge),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(size * 0.46f),
        )
    }
}

@Composable
private fun AodShapePicker(
    selectedShape: AodThumbnailShape,
    cornerRadius: Float,
    shapeRotation: Int,
    onShapeSelected: (AodThumbnailShape) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shapes = remember { AodThumbnailShape.entries.toList() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(GroupShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = stringResource(R.string.aod_customize_thumbnail_shape),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(R.string.aod_customize_thumbnail_shape_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            maxItemsInEachRow = 3,
            modifier = Modifier.fillMaxWidth(),
        ) {
            shapes.forEach { shape ->
                AodShapeOption(
                    shape = shape,
                    modifier = Modifier.weight(1f),
                    selected = shape == selectedShape,
                    cornerRadius = cornerRadius,
                    shapeRotation = shapeRotation,
                    onClick = { onShapeSelected(shape) },
                )
            }
        }
    }
}

@Composable
private fun AodShapeOption(
    shape: AodThumbnailShape,
    modifier: Modifier = Modifier,
    selected: Boolean,
    cornerRadius: Float,
    shapeRotation: Int,
    onClick: () -> Unit,
) {
    val composeShape = shape.toComposeShape(cornerRadius = cornerRadius, startAngle = shapeRotation)
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = tween(220),
        label = "aodShapeOptionContainer",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        },
        animationSpec = tween(220),
        label = "aodShapeOptionBorder",
    )

    Surface(
        modifier =
            modifier
                .heightIn(min = 112.dp)
                .selectable(
                    selected = selected,
                    onClick = onClick,
                    role = Role.RadioButton,
                ),
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        border = androidx.compose.foundation.BorderStroke(1.dp, borderColor),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(48.dp),
                shape = composeShape,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondary,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    val checkAlpha by animateFloatAsState(
                        targetValue = if (selected) 1f else 0f,
                        animationSpec = tween(160),
                        label = "aodShapeOptionCheck",
                    )
                    Icon(
                        imageVector = SfIcons.Check,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp).alpha(checkAlpha),
                    )
                }
            }
            Text(
                text = shape.label(),
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.heightIn(min = 32.dp),
            )
        }
    }
}

@Composable
private fun Modifier.aodPreviewBackground(
    style: AodBackgroundStyle,
    accentColor: Color,
    ambientIntensity: Float,
): Modifier {
    val alpha = ambientIntensity.coerceIn(0f, 1f)
    val brush =
        remember(style, accentColor, alpha) {
            when (style) {
                AodBackgroundStyle.PURE_BLACK -> {
                    Brush.verticalGradient(listOf(Color.Black, Color.Black))
                }

                AodBackgroundStyle.SOFT_RADIAL -> {
                    Brush.radialGradient(
                        colors =
                            listOf(
                                accentColor.copy(alpha = 0.22f * alpha),
                                Color.Black,
                            ),
                    )
                }

                AodBackgroundStyle.TONAL_EDGE -> {
                    Brush.verticalGradient(
                        colors =
                            listOf(
                                accentColor.copy(alpha = 0.18f * alpha),
                                Color.Black,
                                accentColor.copy(alpha = 0.12f * alpha),
                            ),
                    )
                }

                AodBackgroundStyle.AMBIENT_GLOW -> {
                    Brush.radialGradient(
                        colors =
                            listOf(
                                accentColor.copy(alpha = 0.28f * alpha),
                                accentColor.copy(alpha = 0.10f * alpha),
                                Color.Black,
                            ),
                    )
                }

                AodBackgroundStyle.ADAPTIVE_ART -> {
                    Brush.verticalGradient(
                        colors =
                            listOf(
                                accentColor.copy(alpha = 0.32f * alpha),
                                accentColor.copy(alpha = 0.12f * alpha),
                                Color.Black,
                            ),
                    )
                }

                AodBackgroundStyle.FROSTED_WALLPAPER -> {
                    Brush.linearGradient(
                        colors =
                            listOf(
                                Color(0xFF1E1E24).copy(alpha = 0.60f * alpha),
                                Color.Black,
                            ),
                    )
                }

                AodBackgroundStyle.ADAPTIVE_FROSTED -> {
                    Brush.linearGradient(
                        colors =
                            listOf(
                                accentColor.copy(alpha = 0.30f * alpha),
                                Color(0xFF121216),
                                Color.Black,
                            ),
                    )
                }
            }
        }

    return background(brush)
}

@Composable
private fun AodThumbnailShape.label(): String =
    when (this) {
        AodThumbnailShape.ROUNDED -> stringResource(R.string.aod_shape_rounded)
        AodThumbnailShape.SQUARE -> stringResource(R.string.aod_shape_square)
        AodThumbnailShape.CIRCLE -> stringResource(R.string.aod_shape_circle)
        AodThumbnailShape.PILL -> stringResource(R.string.aod_shape_pill)
        AodThumbnailShape.ARCH -> stringResource(R.string.aod_shape_arch)
        AodThumbnailShape.SLANTED -> stringResource(R.string.aod_shape_slanted)
        AodThumbnailShape.DIAMOND -> stringResource(R.string.aod_shape_diamond)
        AodThumbnailShape.PENTAGON -> stringResource(R.string.aod_shape_pentagon)
        AodThumbnailShape.TRIANGLE -> stringResource(R.string.aod_shape_triangle)
        AodThumbnailShape.HEART -> stringResource(R.string.aod_shape_heart)
        AodThumbnailShape.FLOWER -> stringResource(R.string.aod_shape_flower)
        AodThumbnailShape.CLOVER_4 -> stringResource(R.string.aod_shape_clover_4)
        AodThumbnailShape.COOKIE_6 -> stringResource(R.string.aod_shape_cookie_6)
        AodThumbnailShape.COOKIE_9 -> stringResource(R.string.aod_shape_cookie_9)
        AodThumbnailShape.SUNNY -> stringResource(R.string.aod_shape_sunny)
        AodThumbnailShape.SOFT_BURST -> stringResource(R.string.aod_shape_soft_burst)
        AodThumbnailShape.GHOSTISH -> stringResource(R.string.aod_shape_ghostish)
        AodThumbnailShape.PIXEL_CIRCLE -> stringResource(R.string.aod_shape_pixel_circle)
    }

@Composable
private fun AodBackgroundStyle.label(): String =
    when (this) {
        AodBackgroundStyle.PURE_BLACK -> stringResource(R.string.aod_background_pure_black)
        AodBackgroundStyle.SOFT_RADIAL -> stringResource(R.string.aod_background_soft_radial)
        AodBackgroundStyle.TONAL_EDGE -> stringResource(R.string.aod_background_tonal_edge)
        AodBackgroundStyle.AMBIENT_GLOW -> stringResource(R.string.aod_background_ambient_glow)
        AodBackgroundStyle.ADAPTIVE_ART -> stringResource(R.string.aod_background_adaptive_art)
        AodBackgroundStyle.FROSTED_WALLPAPER -> stringResource(R.string.aod_background_frosted_wallpaper)
        AodBackgroundStyle.ADAPTIVE_FROSTED -> stringResource(R.string.aod_background_adaptive_frosted)
    }

@Composable
private fun AodAccentStyle.label(): String =
    when (this) {
        AodAccentStyle.MONOCHROME -> stringResource(R.string.aod_accent_monochrome)
        AodAccentStyle.THEME -> stringResource(R.string.aod_accent_theme)
    }

@Composable
private fun AodContentPosition.label(): String =
    when (this) {
        AodContentPosition.TOP -> stringResource(R.string.aod_position_top)
        AodContentPosition.CENTER -> stringResource(R.string.aod_position_center)
        AodContentPosition.BOTTOM -> stringResource(R.string.aod_position_bottom)
    }

@Composable
private fun AodTextAlignment.label(): String =
    when (this) {
        AodTextAlignment.START -> stringResource(R.string.aod_alignment_start)
        AodTextAlignment.CENTER -> stringResource(R.string.aod_alignment_center)
        AodTextAlignment.END -> stringResource(R.string.aod_alignment_end)
    }

@Composable
private fun AodControlStyle.label(): String =
    when (this) {
        AodControlStyle.FILLED -> stringResource(R.string.aod_control_filled)
        AodControlStyle.TONAL -> stringResource(R.string.aod_control_tonal)
        AodControlStyle.MINIMAL -> stringResource(R.string.aod_control_minimal)
    }

@Composable
private fun AodClockStyle.label(): String =
    when (this) {
        AodClockStyle.BOLD_DIGITAL -> stringResource(R.string.aod_clock_bold_digital)
        AodClockStyle.MINIMAL -> stringResource(R.string.aod_clock_minimal)
        AodClockStyle.ELEGANT_THIN -> stringResource(R.string.aod_clock_elegant_thin)
        AodClockStyle.PIXEL_STACKED -> stringResource(R.string.aod_clock_pixel_stacked)
    }

@Composable
private fun AodUnlockMethod.label(): String =
    when (this) {
        AodUnlockMethod.SLIDE -> stringResource(R.string.aod_unlock_slide)
        AodUnlockMethod.HOLD -> stringResource(R.string.aod_unlock_hold)
    }

private fun AodContentPosition.toBoxAlignment(): Alignment =
    when (this) {
        AodContentPosition.TOP -> Alignment.TopCenter
        AodContentPosition.CENTER -> Alignment.Center
        AodContentPosition.BOTTOM -> Alignment.BottomCenter
    }

private fun AodTextAlignment.toTextAlign(): TextAlign =
    when (this) {
        AodTextAlignment.START -> TextAlign.Start
        AodTextAlignment.CENTER -> TextAlign.Center
        AodTextAlignment.END -> TextAlign.End
    }

private fun AodTextAlignment.toHorizontalAlignment(): Alignment.Horizontal =
    when (this) {
        AodTextAlignment.START -> Alignment.Start
        AodTextAlignment.CENTER -> Alignment.CenterHorizontally
        AodTextAlignment.END -> Alignment.End
    }
