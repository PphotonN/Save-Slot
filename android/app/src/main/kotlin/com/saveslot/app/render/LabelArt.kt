package com.saveslot.app.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lays box art out on the cartridge's label, which is portrait 3:4 (75 × 100 model units).
 *
 * The label's texture coordinates span the whole sticker, so a cover uploaded as it is gets
 * stretched to the label's shape. Instead every cover is scaled to fill the label edge to edge,
 * the way a reprint sticker is cut from a differently shaped box:
 *
 * 1. Plain margins around the artwork (the white or black border of a scan or a product shot) are
 *    trimmed first, so they don't end up printed on the sticker.
 * 2. A platform band along an edge is cut away too: the Game Boy Advance or PlayStation spine
 *    down the left side, the "PlayStation 2" or "Nintendo DS" banner across the top. They are
 *    found by shape rather than by platform: a straight line that runs across nearly the whole
 *    box close to one edge, which artwork almost never has and a printed band always does.
 * 3. The cover is scaled until it covers the label, and the overflow is cropped. Where the crop
 *    window sits is chosen by where the detail is (title, characters), with a pull towards the
 *    centre, so a square jewel case or a landscape SNES box keeps its subject rather than an
 *    arbitrary middle slice.
 */
object LabelArt {

    /** Label width over height, from the model. */
    const val LABEL_ASPECT = 75f / 100f

    /** Side of the downscaled copy used to find borders and detail. */
    private const val ANALYSIS_SIZE = 160

    /** No more than this share of a side is ever trimmed as border. */
    private const val MAX_TRIM = 0.2f

    /** Most the artwork may be stretched along one axis before it is cropped instead. */
    private const val MAX_STRETCH = 0.08f

    /** How strongly the crop is pulled towards the centre, against the detail score. */
    private const val CENTER_PULL = 0.45f

    fun compose(cover: Bitmap, maxHeight: Int): Bitmap {
        val analysis = Analysis(cover)
        val content = analysis.withoutPlatformBand(analysis.trimmedBounds())
        // Up to MAX_STRETCH of the difference in proportions is taken up by scaling the two axes a
        // little differently, which the eye does not notice, so a title set edge to edge keeps its
        // first and last letters. The rest is cropped.
        val contentAspect = content.width().toFloat() / content.height().coerceAtLeast(1)
        val crop = analysis.cropWindow(
            content,
            contentAspect.coerceIn(LABEL_ASPECT / (1f + MAX_STRETCH), LABEL_ASPECT * (1f + MAX_STRETCH)),
        )

        val height = minOf(maxHeight, maxOf(crop.height(), (crop.width() / LABEL_ASPECT).roundToInt()))
            .coerceAtLeast(64)
        val width = (height * LABEL_ASPECT).roundToInt()
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            cover,
            crop,
            Rect(0, 0, width, height),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG),
        )
        analysis.recycle()
        return out
    }

    /** A small copy of the cover, with its pixels, for the border and detail passes. */
    private class Analysis(private val cover: Bitmap) {
        private val scale = ANALYSIS_SIZE.toFloat() / max(cover.width, cover.height)
        private val small: Bitmap = Bitmap.createScaledBitmap(
            cover,
            (cover.width * scale).roundToInt().coerceAtLeast(8),
            (cover.height * scale).roundToInt().coerceAtLeast(8),
            true,
        )
        private val w = small.width
        private val h = small.height
        private val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }

        fun recycle() {
            if (small !== cover) small.recycle()
        }

        /** The cover's rectangle in full-resolution pixels, with plain borders cut off. */
        fun trimmedBounds(): Rect {
            val border = borderColor()
            val maxX = (w * MAX_TRIM).toInt()
            val maxY = (h * MAX_TRIM).toInt()
            var top = 0
            while (top < maxY && isPlainRow(top, border)) top++
            var bottom = h
            while (h - bottom < maxY && isPlainRow(bottom - 1, border)) bottom--
            var left = 0
            while (left < maxX && isPlainColumn(left, border, top, bottom)) left++
            var right = w
            while (w - right < maxX && isPlainColumn(right - 1, border, top, bottom)) right--
            // One extra analysis pixel inwards hides the soft edge left by the downscale.
            if (top > 0) top++
            if (left > 0) left++
            if (bottom < h) bottom--
            if (right < w) right--
            return Rect(
                (left / scale).toInt().coerceIn(0, cover.width - 1),
                (top / scale).toInt().coerceIn(0, cover.height - 1),
                (right / scale).roundToInt().coerceIn(1, cover.width),
                (bottom / scale).roundToInt().coerceIn(1, cover.height),
            )
        }

        /**
         * [content] with a platform spine or banner cut off, when one of its edges has one.
         *
         * Each side is searched, up to [MAX_BAND] of the box in from it, for the line between two
         * columns (or rows) where the colour jumps along nearly the whole box: the straight edge
         * of a printed band. The strongest such line per side is cut at if it is strong enough.
         * The two sides of an axis together never lose more than [MAX_BAND] of it, so a framed
         * cover keeps its subject.
         */
        fun withoutPlatformBand(content: Rect): Rect {
            val l = (content.left * scale).roundToInt()
            val t = (content.top * scale).roundToInt()
            val r = (content.right * scale).roundToInt().coerceAtMost(w)
            val b = (content.bottom * scale).roundToInt().coerceAtMost(h)
            if (r - l < 24 || b - t < 24) return content
            val maxX = ((r - l) * MAX_BAND).toInt()
            val maxY = ((b - t) * MAX_BAND).toInt()

            // A band often has a printed frame of its own (a white keyline between the Game Boy
            // Advance spine and the artwork): after the first edge, look once more just inside it.
            val stepX = ((r - l) * FRAME_STEP).toInt().coerceAtLeast(4)
            val stepY = ((b - t) * FRAME_STEP).toInt().coerceAtLeast(4)
            var left = bandEdge(from = l, to = l + maxX, vertical = true, span = t until b)
                ?.let { e -> bandEdge(from = e, to = e + stepX, vertical = true, span = t until b) ?: e }
                ?.let { it - l } ?: 0
            var right = bandEdge(from = r - maxX, to = r, vertical = true, span = t until b)
                ?.let { e -> bandEdge(from = e - stepX, to = e, vertical = true, span = t until b) ?: e }
                ?.let { r - it } ?: 0
            var top = bandEdge(from = t, to = t + maxY, vertical = false, span = l until r)
                ?.let { e -> bandEdge(from = e, to = e + stepY, vertical = false, span = l until r) ?: e }
                ?.let { it - t } ?: 0
            // A box carries its platform band on one side only. With a spine found, a line across
            // the top or bottom is the artwork's own: the tall letters of its title.
            if (left > 0 || right > 0) top = 0
            // Along the bottom a band (the SNES "Super Nintendo" bar, a rating strip) is shallow and
            // its edge ruler-straight; a title block there must stay, so the bar is stricter.
            val maxBottom = ((b - t) * MAX_BOTTOM_BAND).toInt()
            var bottom = bandEdge(
                from = b - maxBottom,
                to = b,
                vertical = false,
                span = l until r,
                minStrength = BOTTOM_EDGE_STRENGTH,
            )?.let { b - it } ?: 0
            if (left > 0 || right > 0) bottom = 0
            // Never both sides of an axis beyond the limit: keep the nearer, narrower band.
            if (left + right > maxX) { if (left <= right) right = 0 else left = 0 }
            if (top + bottom > maxY) { if (top <= bottom) bottom = 0 else top = 0 }
            if (left == 0 && right == 0 && top == 0 && bottom == 0) return content
            return Rect(
                content.left + (left / scale).roundToInt(),
                content.top + (top / scale).roundToInt(),
                content.right - (right / scale).roundToInt(),
                content.bottom - (bottom / scale).roundToInt(),
            )
        }

        /**
         * The analysis coordinate of the strongest band edge between [from] and [to], or null.
         * [vertical] looks for a vertical line (a spine) across the rows in [span]; otherwise a
         * horizontal one (a banner) across the columns in [span].
         */
        private fun bandEdge(
            from: Int,
            to: Int,
            vertical: Boolean,
            span: IntRange,
            minStrength: Float = BAND_EDGE_STRENGTH,
        ): Int? {
            val limit = if (vertical) w else h
            var best = -1
            var bestStrength = 0f
            // Two pixels either side of the candidate: a printed edge softened by the downscale
            // still reads as one jump.
            for (line in maxOf(from + 3, 3)..minOf(to - 3, limit - 3)) {
                var hits = 0
                for (along in span) {
                    val a = if (vertical) px[along * w + line - 2] else px[(line - 2) * w + along]
                    val c = if (vertical) px[along * w + line + 1] else px[(line + 1) * w + along]
                    if (diff(a, c) >= EDGE_JUMP) hits++
                }
                val strength = hits.toFloat() / span.count().coerceAtLeast(1)
                if (strength > bestStrength) {
                    bestStrength = strength
                    best = line
                }
            }
            return best.takeIf { bestStrength >= minStrength }
        }

        /**
         * The largest [aspect] window inside [content], placed where the detail is. Coordinates
         * are full-resolution.
         */
        fun cropWindow(content: Rect, aspect: Float): Rect {
            val cw = content.width()
            val ch = content.height()
            if (cw <= 0 || ch <= 0) return Rect(0, 0, cover.width, cover.height)
            val contentAspect = cw.toFloat() / ch
            return if (contentAspect > aspect) {
                val windowW = (ch * aspect).roundToInt().coerceIn(1, cw)
                val x = content.left + bestOffset(cw - windowW, windowW, content, horizontal = true)
                Rect(x, content.top, x + windowW, content.bottom)
            } else {
                val windowH = (cw / aspect).roundToInt().coerceIn(1, ch)
                val y = content.top + bestOffset(ch - windowH, windowH, content, horizontal = false)
                Rect(content.left, y, content.right, y + windowH)
            }
        }

        /** Offset in full-resolution pixels (0..slack) of the window with the best detail score. */
        private fun bestOffset(slack: Int, window: Int, content: Rect, horizontal: Boolean): Int {
            if (slack <= 0) return 0
            // Detail per analysis line across the cropped axis: summed colour gradient.
            val from = ((if (horizontal) content.left else content.top) * scale).toInt()
            val to = ((if (horizontal) content.right else content.bottom) * scale).roundToInt()
                .coerceAtMost(if (horizontal) w else h)
            val lines = (to - from).coerceAtLeast(1)
            val energy = FloatArray(lines)
            for (i in 0 until lines) {
                val line = from + i
                var sum = 0f
                if (horizontal) {
                    if (line + 1 < w) for (y in 0 until h) sum += diff(px[y * w + line], px[y * w + line + 1])
                    for (y in 0 until h - 1) sum += diff(px[y * w + line], px[(y + 1) * w + line])
                } else {
                    if (line + 1 < h) for (x in 0 until w) sum += diff(px[line * w + x], px[(line + 1) * w + x])
                    for (x in 0 until w - 1) sum += diff(px[line * w + x], px[line * w + x + 1])
                }
                energy[i] = sum
            }
            val windowLines = (window * scale).roundToInt().coerceIn(1, lines)
            val positions = lines - windowLines
            if (positions <= 0) return slack / 2
            var running = 0f
            for (i in 0 until windowLines) running += energy[i]
            val sums = FloatArray(positions + 1)
            sums[0] = running
            for (p in 1..positions) {
                running += energy[p + windowLines - 1] - energy[p - 1]
                sums[p] = running
            }
            val best = sums.max().takeIf { it > 0f } ?: return slack / 2
            var bestP = positions / 2
            var bestScore = -Float.MAX_VALUE
            for (p in 0..positions) {
                val offCentre = abs(p - positions / 2f) / (positions / 2f)
                val score = sums[p] / best - CENTER_PULL * offCentre
                if (score > bestScore) {
                    bestScore = score
                    bestP = p
                }
            }
            return (bestP.toFloat() / positions * slack).roundToInt().coerceIn(0, slack)
        }

        private fun borderColor(): Int {
            val corners = intArrayOf(px[0], px[w - 1], px[(h - 1) * w], px[h * w - 1])
            // The colour most corners agree on; a cover whose corners all differ has no border.
            return corners.maxBy { c -> corners.count { diff(it, c) < TOLERANCE } }
        }

        /**
         * A row of border: either the border's own colour, or (for a product photo on a studio
         * sweep, whose background shades from corner to corner) one smooth tone close to it.
         */
        private fun isPlainRow(y: Int, border: Int): Boolean =
            isPlainLine(border, 0 until w) { x -> px[y * w + x] }

        private fun isPlainColumn(x: Int, border: Int, top: Int, bottom: Int): Boolean =
            isPlainLine(border, top until bottom) { y -> px[y * w + x] }

        private inline fun isPlainLine(border: Int, range: IntRange, pixel: (Int) -> Int): Boolean {
            val count = range.count().coerceAtLeast(1)
            val allowed = count * 0.03f
            var off = 0
            for (i in range) if (diff(pixel(i), border) >= TOLERANCE) off++
            if (off <= allowed) return true
            // Smooth line: every pixel near the line's own mean tone, and that tone near the border.
            var r = 0L
            var g = 0L
            var b = 0L
            for (i in range) {
                val c = pixel(i)
                r += Color.red(c); g += Color.green(c); b += Color.blue(c)
            }
            val mean = Color.rgb((r / count).toInt(), (g / count).toInt(), (b / count).toInt())
            if (diff(mean, border) >= GRADIENT_TOLERANCE) return false
            off = 0
            for (i in range) if (diff(pixel(i), mean) >= TOLERANCE) off++
            return off <= allowed
        }

        private fun diff(a: Int, b: Int): Float =
            (abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) +
                abs(Color.blue(a) - Color.blue(b))).toFloat()

        private companion object {
            /** Summed RGB distance under which two pixels count as the same flat colour. */
            const val TOLERANCE = 42f

            /** How far a smooth background's tone may drift from the corner colour. */
            const val GRADIENT_TOLERANCE = 120f

            /** Colour jump across a band's printed edge. */
            const val EDGE_JUMP = 70f

            /** Share of the box a band edge must run along; artwork lines rarely come close. */
            const val BAND_EDGE_STRENGTH = 0.8f

            /** How far in from an edge a band may reach. */
            const val MAX_BAND = 0.26f

            /** How far up from the bottom edge a band may reach. */
            const val MAX_BOTTOM_BAND = 0.2f

            /** How far past a band's edge its own printed frame may reach. */
            const val FRAME_STEP = 0.12f

            /** The bottom bar's edge must be straighter than other bands'. */
            const val BOTTOM_EDGE_STRENGTH = 0.86f
        }
    }
}
