package com.sahl.hub

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * High-craft bespoke offline app icon drawable for uninstalled Sahl Suite apps.
 * Renders a layered Sahl squircle with subtle top sheen and a tailored minimalist geometric
 * glyph for every app in the Sahl family — zero external dependencies, crisp at any DPI.
 */
class AppGlyphDrawable(
    private val appId: String,
    private val category: String,
    private val accentColor: Int,
    private val dark: Boolean,
) : Drawable() {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val glyphStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glyphFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val goldAccent = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = SahlUi.GOLD
        style = Paint.Style.FILL
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return

        val r = w * 0.28f
        val rect = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())

        // Layered subtle vertical gradient for tactile depth
        val topColor = blendColor(accentColor, Color.WHITE, if (dark) 0.14f else 0.10f)
        val bottomColor = blendColor(accentColor, Color.BLACK, 0.18f)
        bgPaint.shader = LinearGradient(rect.left, rect.top, rect.left, rect.bottom, topColor, bottomColor, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, r, r, bgPaint)

        // Subtle inner rim
        borderPaint.strokeWidth = (w * 0.025f).coerceAtLeast(1f)
        borderPaint.color = if (dark) 0x33FFFFFF else 0x22000000
        val inset = borderPaint.strokeWidth / 2f
        canvas.drawRoundRect(
            RectF(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset),
            r - inset,
            r - inset,
            borderPaint,
        )

        // Draw centered geometric glyph in normalized 0..24 coordinate space
        canvas.save()
        val pad = w * 0.22f
        val scale = (w - pad * 2f) / 24f
        canvas.translate(rect.left + pad, rect.top + pad)
        canvas.scale(scale, scale)

        glyphStroke.strokeWidth = 2.0f
        drawGlyph(canvas, appId.lowercase(), category.lowercase())
        canvas.restore()
    }

    private fun drawGlyph(c: Canvas, id: String, cat: String) {
        when {
            id.contains("adhan") -> {
                // Crescent moon + star dot
                val path = Path().apply {
                    addCircle(11.5f, 12f, 7.5f, Path.Direction.CW)
                }
                val cut = Path().apply {
                    addCircle(15f, 9.5f, 6.2f, Path.Direction.CW)
                }
                path.op(cut, Path.Op.DIFFERENCE)
                c.drawPath(path, glyphFill)
                c.drawCircle(17.2f, 7.2f, 1.5f, goldAccent)
            }
            id.contains("qibla") -> {
                // Compass circle + north diamond
                c.drawCircle(12f, 12f, 8.2f, glyphStroke)
                val needle = Path().apply {
                    moveTo(12f, 5.5f)
                    lineTo(14.5f, 12f)
                    lineTo(12f, 18.5f)
                    lineTo(9.5f, 12f)
                    close()
                }
                c.drawPath(needle, glyphFill)
                c.drawCircle(12f, 12f, 1.4f, goldAccent)
            }
            id.contains("phone") -> {
                // Clean handset curve
                val p = Path().apply {
                    moveTo(6.5f, 5f)
                    lineTo(9.5f, 5f)
                    lineTo(10.5f, 9.2f)
                    lineTo(8.3f, 10.6f)
                    quadTo(9.8f, 14.2f, 13.4f, 15.7f)
                    lineTo(14.8f, 13.5f)
                    lineTo(19f, 14.5f)
                    lineTo(19f, 17.5f)
                    quadTo(19f, 19.2f, 17f, 19f)
                    quadTo(7f, 18f, 5f, 7f)
                    quadTo(4.8f, 5f, 6.5f, 5f)
                    close()
                }
                c.drawPath(p, glyphFill)
            }
            id.contains("contacts") -> {
                // Person head & shoulders
                c.drawCircle(12f, 8.2f, 3.6f, glyphFill)
                val body = Path().apply {
                    moveTo(5.2f, 19f)
                    quadTo(5.2f, 13.8f, 12f, 13.8f)
                    quadTo(18.8f, 13.8f, 18.8f, 19f)
                    close()
                }
                c.drawPath(body, glyphFill)
            }
            id.contains("messages") -> {
                // Speech bubble
                c.drawRoundRect(RectF(4f, 5f, 20f, 16f), 3.5f, 3.5f, glyphFill)
                val tail = Path().apply {
                    moveTo(7.5f, 15.5f)
                    lineTo(6f, 19.5f)
                    lineTo(11.5f, 15.5f)
                    close()
                }
                c.drawPath(tail, glyphFill)
            }
            id.contains("tasks") -> {
                // Rounded box + bold check
                c.drawRoundRect(RectF(4.5f, 4.5f, 19.5f, 19.5f), 4f, 4f, glyphStroke)
                val check = Path().apply {
                    moveTo(8.2f, 12.2f)
                    lineTo(11f, 15f)
                    lineTo(16.2f, 9.2f)
                }
                c.drawPath(check, glyphStroke)
            }
            id.contains("notes") -> {
                // Document sheet with text lines
                c.drawRoundRect(RectF(5.5f, 4f, 18.5f, 20f), 2.8f, 2.8f, glyphStroke)
                c.drawLine(8.5f, 9f, 15.5f, 9f, glyphStroke)
                c.drawLine(8.5f, 12.5f, 15.5f, 12.5f, glyphStroke)
                c.drawLine(8.5f, 16f, 13f, 16f, glyphStroke)
            }
            id.contains("bookmarks") -> {
                // Bookmark ribbon
                val bm = Path().apply {
                    moveTo(7f, 4.5f)
                    lineTo(17f, 4.5f)
                    lineTo(17f, 19.5f)
                    lineTo(12f, 16f)
                    lineTo(7f, 19.5f)
                    close()
                }
                c.drawPath(bm, glyphFill)
            }
            id.contains("calendar") -> {
                // Calendar frame + dots
                c.drawRoundRect(RectF(4.5f, 6f, 19.5f, 19.5f), 3f, 3f, glyphStroke)
                c.drawLine(4.5f, 10.2f, 19.5f, 10.2f, glyphStroke)
                c.drawLine(8.5f, 4f, 8.5f, 7.2f, glyphStroke)
                c.drawLine(15.5f, 4f, 15.5f, 7.2f, glyphStroke)
                c.drawCircle(9.2f, 14.5f, 1.3f, goldAccent)
                c.drawCircle(14.8f, 14.5f, 1.3f, glyphFill)
            }
            id.contains("clock") -> {
                // Clock face + hands
                c.drawCircle(12f, 12f, 8f, glyphStroke)
                c.drawLine(12f, 12f, 12f, 7.5f, glyphStroke)
                c.drawLine(12f, 12f, 15.5f, 13.5f, glyphStroke)
                c.drawCircle(12f, 12f, 1.3f, goldAccent)
            }
            id.contains("calc") -> {
                // Calculator grid
                c.drawRoundRect(RectF(5.5f, 4f, 18.5f, 20f), 3f, 3f, glyphStroke)
                c.drawRect(8f, 6.8f, 16f, 9.5f, glyphFill)
                c.drawCircle(9.2f, 13f, 1.1f, glyphFill)
                c.drawCircle(12f, 13f, 1.1f, glyphFill)
                c.drawCircle(14.8f, 13f, 1.1f, goldAccent)
                c.drawCircle(9.2f, 16.5f, 1.1f, glyphFill)
                c.drawCircle(12f, 16.5f, 1.1f, glyphFill)
                c.drawCircle(14.8f, 16.5f, 1.1f, goldAccent)
            }
            id.contains("pdf") -> {
                // Document with folded corner
                val doc = Path().apply {
                    moveTo(6f, 4f)
                    lineTo(14.5f, 4f)
                    lineTo(18.5f, 8f)
                    lineTo(18.5f, 20f)
                    lineTo(6f, 20f)
                    close()
                }
                c.drawPath(doc, glyphStroke)
                c.drawLine(9f, 13.5f, 15.5f, 13.5f, glyphStroke)
                c.drawLine(9f, 16.5f, 13.5f, 16.5f, glyphStroke)
            }
            id.contains("voice") -> {
                // Microphone
                c.drawRoundRect(RectF(9.2f, 4.2f, 14.8f, 13.2f), 2.8f, 2.8f, glyphFill)
                val arc = RectF(6.8f, 8f, 17.2f, 16.2f)
                c.drawArc(arc, 0f, 180f, false, glyphStroke)
                c.drawLine(12f, 16.2f, 12f, 19.5f, glyphStroke)
                c.drawLine(9f, 19.5f, 15f, 19.5f, glyphStroke)
            }
            id.contains("recorder") -> {
                // Audio waveform bars
                c.drawLine(5.5f, 10f, 5.5f, 14f, glyphStroke)
                c.drawLine(9f, 7f, 9f, 17f, glyphStroke)
                c.drawLine(12.5f, 4.8f, 12.5f, 19.2f, glyphStroke)
                c.drawLine(16f, 8f, 16f, 16f, glyphStroke)
                c.drawLine(19f, 10.5f, 19f, 13.5f, glyphStroke)
            }
            id.contains("camera") -> {
                // Camera body + lens
                c.drawRoundRect(RectF(4f, 7.2f, 20f, 18.2f), 3f, 3f, glyphStroke)
                c.drawRoundRect(RectF(8.5f, 5f, 15.5f, 7.4f), 1.5f, 1.5f, glyphFill)
                c.drawCircle(12f, 12.8f, 3.1f, glyphStroke)
                c.drawCircle(12f, 12.8f, 1.2f, goldAccent)
            }
            id.contains("gallery") -> {
                // Picture frame + mountain & sun
                c.drawRoundRect(RectF(4.5f, 5f, 19.5f, 19f), 3f, 3f, glyphStroke)
                c.drawCircle(9f, 9.5f, 1.5f, goldAccent)
                val mt = Path().apply {
                    moveTo(6.5f, 17f)
                    lineTo(11f, 12f)
                    lineTo(13.5f, 14.5f)
                    lineTo(15.8f, 11.5f)
                    lineTo(18f, 17f)
                    close()
                }
                c.drawPath(mt, glyphFill)
            }
            id.contains("files") -> {
                // Folder
                val folder = Path().apply {
                    moveTo(4f, 7f)
                    lineTo(9.5f, 7f)
                    lineTo(11.3f, 9f)
                    lineTo(20f, 9f)
                    lineTo(20f, 18.5f)
                    lineTo(4f, 18.5f)
                    close()
                }
                c.drawPath(folder, glyphStroke)
            }
            id.contains("weather") -> {
                // Sun + cloud
                c.drawCircle(9.5f, 9.2f, 3.2f, goldAccent)
                c.drawRoundRect(RectF(7f, 11.8f, 19.2f, 17.6f), 2.9f, 2.9f, glyphFill)
                c.drawCircle(13.5f, 11.8f, 3.2f, glyphFill)
            }
            id.contains("maps") -> {
                // Location pin
                c.drawCircle(12f, 9.8f, 5.2f, glyphStroke)
                val tip = Path().apply {
                    moveTo(7.8f, 12.8f)
                    lineTo(12f, 19.8f)
                    lineTo(16.2f, 12.8f)
                }
                c.drawPath(tip, glyphStroke)
                c.drawCircle(12f, 9.8f, 1.8f, goldAccent)
            }
            id.contains("tools") -> {
                // Sliders / toolkit
                c.drawLine(5f, 8f, 19f, 8f, glyphStroke)
                c.drawCircle(9.5f, 8f, 2.2f, glyphFill)
                c.drawLine(5f, 16f, 19f, 16f, glyphStroke)
                c.drawCircle(14.5f, 16f, 2.2f, goldAccent)
            }
            id.contains("sync") -> {
                // Two opposing sync arrows
                c.drawArc(RectF(5.5f, 5.5f, 18.5f, 18.5f), -40f, 150f, false, glyphStroke)
                c.drawArc(RectF(5.5f, 5.5f, 18.5f, 18.5f), 140f, 150f, false, glyphStroke)
                c.drawCircle(17.5f, 8.2f, 1.4f, goldAccent)
                c.drawCircle(6.5f, 15.8f, 1.4f, glyphFill)
            }
            id.contains("home") -> {
                // Minimal house / theme prism
                val house = Path().apply {
                    moveTo(4.5f, 11.5f)
                    lineTo(12f, 5f)
                    lineTo(19.5f, 11.5f)
                    moveTo(6.8f, 10f)
                    lineTo(6.8f, 18.8f)
                    lineTo(17.2f, 18.8f)
                    lineTo(17.2f, 10f)
                }
                c.drawPath(house, glyphStroke)
                c.drawCircle(12f, 13.5f, 1.6f, goldAccent)
            }
            id.contains("kids") -> {
                // Playful 4-point sparkle star
                val star = Path().apply {
                    moveTo(12f, 4f)
                    quadTo(12f, 12f, 20f, 12f)
                    quadTo(12f, 12f, 12f, 20f)
                    quadTo(12f, 12f, 4f, 12f)
                    quadTo(12f, 12f, 12f, 4f)
                    close()
                }
                c.drawPath(star, glyphFill)
                c.drawCircle(17.5f, 6.5f, 1.4f, goldAccent)
            }
            id.contains("tv") -> {
                // TV screen + stand
                c.drawRoundRect(RectF(4f, 5.5f, 20f, 16f), 2.5f, 2.5f, glyphStroke)
                c.drawLine(9f, 19f, 15f, 19f, glyphStroke)
                c.drawLine(12f, 16f, 12f, 19f, glyphStroke)
            }
            id.contains("hub") -> {
                // Verified shield
                val shield = Path().apply {
                    moveTo(12f, 4f)
                    lineTo(19f, 6.8f)
                    lineTo(19f, 12.2f)
                    quadTo(19f, 17.2f, 12f, 20f)
                    quadTo(5f, 17.2f, 5f, 12.2f)
                    lineTo(5f, 6.8f)
                    close()
                }
                c.drawPath(shield, glyphStroke)
                val check = Path().apply {
                    moveTo(8.8f, 12f)
                    lineTo(11.1f, 14.3f)
                    lineTo(15.5f, 9.6f)
                }
                c.drawPath(check, glyphStroke)
            }
            else -> {
                // Fallback clean diamond emblem for auto-discovered apps
                val d = Path().apply {
                    moveTo(12f, 4.5f)
                    lineTo(19.5f, 12f)
                    lineTo(12f, 19.5f)
                    lineTo(4.5f, 12f)
                    close()
                }
                c.drawPath(d, glyphStroke)
                c.drawCircle(12f, 12f, 2.2f, goldAccent)
            }
        }
    }

    override fun setAlpha(alpha: Int) {
        bgPaint.alpha = alpha
        glyphStroke.alpha = alpha
        glyphFill.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        glyphStroke.colorFilter = colorFilter
        glyphFill.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun blendColor(base: Int, target: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val r = (Color.red(base) * inv + Color.red(target) * ratio).toInt().coerceIn(0, 255)
        val g = (Color.green(base) * inv + Color.green(target) * ratio).toInt().coerceIn(0, 255)
        val b = (Color.blue(base) * inv + Color.blue(target) * ratio).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}
