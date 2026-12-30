/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package com.music.bitchord.data.settings

/**
 * The AOD mode choices, copied from ArchiveTune's PreferenceKeys.kt. The
 * values themselves live on [AppSettings] as `aod*` flows; these enums are
 * what they hold, persisted by name.
 */

enum class AodThumbnailShape {
    ROUNDED,
    SQUARE,
    CIRCLE,
    PILL,
    ARCH,
    SLANTED,
    DIAMOND,
    PENTAGON,
    TRIANGLE,
    HEART,
    FLOWER,
    CLOVER_4,
    COOKIE_6,
    COOKIE_9,
    SUNNY,
    SOFT_BURST,
    GHOSTISH,
    PIXEL_CIRCLE,
}

enum class AodBackgroundStyle {
    PURE_BLACK,
    SOFT_RADIAL,
    TONAL_EDGE,
    AMBIENT_GLOW,
    ADAPTIVE_ART,
    FROSTED_WALLPAPER,
    ADAPTIVE_FROSTED,
}

enum class AodAccentStyle {
    MONOCHROME,
    THEME,
}

enum class AodContentPosition {
    TOP,
    CENTER,
    BOTTOM,
}

enum class AodTextAlignment {
    START,
    CENTER,
    END,
}

enum class AodControlStyle {
    FILLED,
    TONAL,
    MINIMAL,
}

enum class AodUnlockMethod {
    SLIDE,
    HOLD,
}

enum class AodClockStyle {
    BOLD_DIGITAL,
    MINIMAL,
    ELEGANT_THIN,
    PIXEL_STACKED,
}

