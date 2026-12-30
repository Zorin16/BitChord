/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 */

package com.music.bitchord.ui.aod

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.settings.AodThumbnailShape
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

fun AodThumbnailShape.supportsArtworkGlowShadow(): Boolean =
    when (this) {
        AodThumbnailShape.FLOWER,
        AodThumbnailShape.CLOVER_4,
        AodThumbnailShape.COOKIE_6,
        AodThumbnailShape.COOKIE_9,
        AodThumbnailShape.SUNNY,
        AodThumbnailShape.SOFT_BURST,
        -> false

        else -> true
    }

/**
 * The artwork outline for this shape, turned by [startAngle] degrees.
 *
 * ArchiveTune draws these with Material 3's expressive `MaterialShapes`,
 * which BitChord's material3 (BOM 2024.12.01, 1.3.x) does not have — the
 * expressive API only arrived in 1.4. Each shape is therefore traced here
 * instead: polygons and scalloped discs from a polar radius, the heart and
 * the ghost from beziers. Close to the expressive originals rather than
 * identical; if material3 is ever bumped past 1.4 these can go back to
 * `MaterialShapes.… .toShape(startAngle)`.
 */
@Composable
fun AodThumbnailShape.toComposeShape(
    cornerRadius: Float,
    startAngle: Int,
): Shape =
    when (this) {
        AodThumbnailShape.ROUNDED -> {
            remember(cornerRadius) {
                RoundedCornerShape(cornerRadius.coerceIn(0f, 128f).dp)
            }
        }

        AodThumbnailShape.CIRCLE -> CircleShape

        AodThumbnailShape.PILL -> RoundedCornerShape(percent = 50)

        AodThumbnailShape.SQUARE -> remember(startAngle) { polygonShape(sides = 4, startAngle = startAngle) }
        AodThumbnailShape.DIAMOND -> remember(startAngle) { polygonShape(sides = 4, startAngle = startAngle + 45) }
        AodThumbnailShape.PENTAGON -> remember(startAngle) { polygonShape(sides = 5, startAngle = startAngle) }
        AodThumbnailShape.TRIANGLE -> remember(startAngle) { polygonShape(sides = 3, startAngle = startAngle) }

        AodThumbnailShape.ARCH -> remember(startAngle) { archShape(startAngle) }
        AodThumbnailShape.SLANTED -> remember(startAngle) { slantedShape(startAngle) }
        AodThumbnailShape.HEART -> remember(startAngle) { heartShape(startAngle) }
        AodThumbnailShape.GHOSTISH -> remember(startAngle) { ghostShape(startAngle) }

        AodThumbnailShape.FLOWER ->
            remember(startAngle) { scallopShape(lobes = 8, depth = 0.16f, startAngle = startAngle) }
        AodThumbnailShape.CLOVER_4 ->
            remember(startAngle) { scallopShape(lobes = 4, depth = 0.22f, startAngle = startAngle) }
        AodThumbnailShape.COOKIE_6 ->
            remember(startAngle) { scallopShape(lobes = 6, depth = 0.07f, startAngle = startAngle) }
        AodThumbnailShape.COOKIE_9 ->
            remember(startAngle) { scallopShape(lobes = 9, depth = 0.05f, startAngle = startAngle) }
        AodThumbnailShape.SUNNY ->
            remember(startAngle) { scallopShape(lobes = 12, depth = 0.13f, startAngle = startAngle, sharp = true) }
        AodThumbnailShape.SOFT_BURST ->
            remember(startAngle) { scallopShape(lobes = 12, depth = 0.20f, startAngle = startAngle) }
        AodThumbnailShape.PIXEL_CIRCLE ->
            remember(startAngle) { pixelCircleShape(startAngle) }
    }

/** A point on the unit disc, [angleDeg] clockwise from twelve o'clock, scaled into [size]. */
private fun polar(size: Size, radius: Float, angleDeg: Float): Pair<Float, Float> {
    val rad = (angleDeg - 90f) * PI.toFloat() / 180f
    val r = radius * minOf(size.width, size.height) / 2f
    return size.width / 2f + r * cos(rad) to size.height / 2f + r * sin(rad)
}

/** Traces [points] (angle degrees to radius, 1 = touching the box) as a closed outline. */
private fun polarShape(points: List<Pair<Float, Float>>): Shape = GenericShape { size, _ ->
    points.forEachIndexed { index, (angle, radius) ->
        val (x, y) = polar(size, radius, angle)
        if (index == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

private fun polygonShape(sides: Int, startAngle: Int): Shape =
    polarShape((0 until sides).map { startAngle + it * 360f / sides to 1f })

/**
 * A disc whose radius breathes [lobes] times round the circle, dipping
 * [depth] of the way in between lobes. [sharp] makes the lobes pointed
 * (a sun) rather than rounded (a flower).
 */
private fun scallopShape(lobes: Int, depth: Float, startAngle: Int, sharp: Boolean = false): Shape {
    val steps = lobes * 24
    return polarShape(
        (0 until steps).map { step ->
            val angle = step * 360f / steps
            val wave = cos(lobes * angle * PI.toFloat() / 180f)
            val lift = if (sharp) abs(wave) else (wave + 1f) / 2f
            startAngle + angle to (1f - depth + depth * lift)
        },
    )
}

/** A circle drawn on a coarse grid: the radius only changes in steps. */
private fun pixelCircleShape(startAngle: Int): Shape {
    val steps = 48
    return polarShape(
        (0 until steps).map { step ->
            val angle = step * 360f / steps
            val snapped = (angle / 15f).toInt() * 15f
            val wobble = 0.94f + 0.06f * cos(4f * snapped * PI.toFloat() / 180f)
            startAngle + angle to wobble
        },
    )
}

/** Flat foot, semicircular head. Turned as a whole by [startAngle]. */
private fun archShape(startAngle: Int): Shape = GenericShape { size, _ ->
    val path = Path().apply {
        moveTo(0f, size.height)
        lineTo(0f, size.height * 0.42f)
        cubicTo(
            0f, size.height * 0.12f,
            size.width * 0.22f, 0f,
            size.width / 2f, 0f,
        )
        cubicTo(
            size.width * 0.78f, 0f,
            size.width, size.height * 0.12f,
            size.width, size.height * 0.42f,
        )
        lineTo(size.width, size.height)
        close()
    }
    addPath(path.rotated(size, startAngle))
}

/** A parallelogram leaning right, as the expressive Slanted does. */
private fun slantedShape(startAngle: Int): Shape = GenericShape { size, _ ->
    val lean = size.width * 0.18f
    val path = Path().apply {
        moveTo(lean, 0f)
        lineTo(size.width, 0f)
        lineTo(size.width - lean, size.height)
        lineTo(0f, size.height)
        close()
    }
    addPath(path.rotated(size, startAngle))
}

private fun heartShape(startAngle: Int): Shape = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    val path = Path().apply {
        moveTo(w / 2f, h * 0.92f)
        cubicTo(w * 0.08f, h * 0.62f, 0f, h * 0.42f, 0f, h * 0.26f)
        cubicTo(0f, h * 0.08f, w * 0.14f, 0f, w * 0.28f, 0f)
        cubicTo(w * 0.40f, 0f, w * 0.48f, h * 0.07f, w / 2f, h * 0.16f)
        cubicTo(w * 0.52f, h * 0.07f, w * 0.60f, 0f, w * 0.72f, 0f)
        cubicTo(w * 0.86f, 0f, w, h * 0.08f, w, h * 0.26f)
        cubicTo(w, h * 0.42f, w * 0.92f, h * 0.62f, w / 2f, h * 0.92f)
        close()
    }
    addPath(path.rotated(size, startAngle))
}

/** Rounded head, straight sides, a wavy hem. */
private fun ghostShape(startAngle: Int): Shape = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    val hem = h * 0.88f
    val path = Path().apply {
        moveTo(0f, hem)
        lineTo(0f, h * 0.40f)
        cubicTo(0f, h * 0.14f, w * 0.22f, 0f, w / 2f, 0f)
        cubicTo(w * 0.78f, 0f, w, h * 0.14f, w, h * 0.40f)
        lineTo(w, hem)
        // Three scallops along the foot, right to left.
        val scallop = w / 3f
        for (i in 0 until 3) {
            val right = w - i * scallop
            cubicTo(
                right - scallop * 0.25f, h,
                right - scallop * 0.75f, h,
                right - scallop, hem,
            )
        }
        close()
    }
    addPath(path.rotated(size, startAngle))
}

/** This path turned [degrees] clockwise about the centre of [size]. */
private fun Path.rotated(size: Size, degrees: Int): Path {
    if (degrees % 360 == 0) return this
    val rad = degrees * PI.toFloat() / 180f
    val cos = cos(rad)
    val sin = sin(rad)
    val cx = size.width / 2f
    val cy = size.height / 2f
    val matrix = androidx.compose.ui.graphics.Matrix().apply {
        // Row-major 4x4, as Compose's Matrix stores it: rotate about (cx, cy).
        this[0, 0] = cos
        this[0, 1] = -sin
        this[0, 3] = cx - cos * cx + sin * cy
        this[1, 0] = sin
        this[1, 1] = cos
        this[1, 3] = cy - sin * cx - cos * cy
    }
    return Path().apply { addPath(this@rotated); transform(matrix) }
}
