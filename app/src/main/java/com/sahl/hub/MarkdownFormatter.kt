package com.sahl.hub

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Pure zero-dependency Markdown release-notes formatter and relative-time / speed helpers.
 */
object MarkdownFormatter {

    private val LINK_REGEX = Regex("\\[([^\\]]+)]\\(([^)]+)\\)")
    private val HEADING_REGEX = Regex("^(#{1,3})\\s+(.+)$")
    private val BULLET_REGEX = Regex("^\\s*[-*•+]\\s+(.+)$")

    /**
     * Converts cleaned GitHub release-note Markdown into a styled [SpannableStringBuilder]
     * supporting headings (`#`/`##`/`###`), bullet items (`-`/`*`), `**bold**`, and `` `code` ``.
     */
    fun formatReleaseNotes(
        raw: String,
        p: SahlUi.Palette,
    ): CharSequence {
        val cleaned = BatchInstallQueue.cleanReleaseNotes(raw)
        if (cleaned.isBlank()) return ""

        val out = SpannableStringBuilder()
        val lines = cleaned.lines()
        lines.forEachIndexed { idx, origLine ->
            val trimmed = origLine.trim()
            if (trimmed.isEmpty()) {
                if (out.isNotEmpty() && !out.endsWith("\n\n")) out.append("\n")
                return@forEachIndexed
            }

            val heading = HEADING_REGEX.matchEntire(trimmed)
            val bullet = BULLET_REGEX.matchEntire(origLine)

            when {
                heading != null -> {
                    val level = heading.groupValues[1].length
                    val text = stripLinks(heading.groupValues[2].trim())
                    val start = out.length
                    appendInline(out, text, p, baseBold = true)
                    val end = out.length
                    out.setSpan(ForegroundColorSpan(p.green), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (level <= 2) {
                        out.setSpan(RelativeSizeSpan(1.07f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                bullet != null -> {
                    val bulletStart = out.length
                    out.append("• ")
                    out.setSpan(ForegroundColorSpan(p.green), bulletStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(StyleSpan(Typeface.BOLD), bulletStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    appendInline(out, stripLinks(bullet.groupValues[1].trim()), p, baseBold = false)
                }
                else -> {
                    appendInline(out, stripLinks(trimmed), p, baseBold = false)
                }
            }

            if (idx < lines.lastIndex) {
                out.append("\n")
            }
        }
        // Trim trailing newlines
        while (out.isNotEmpty() && out[out.length - 1] == '\n') {
            out.delete(out.length - 1, out.length)
        }
        return out
    }

    internal fun stripLinks(line: String): String =
        LINK_REGEX.replace(line) { it.groupValues[1] }

    private fun appendInline(
        out: SpannableStringBuilder,
        text: String,
        p: SahlUi.Palette,
        baseBold: Boolean,
    ) {
        val segStart = out.length
        var i = 0
        while (i < text.length) {
            // Bold **...**
            if (i + 1 < text.length && text[i] == '*' && text[i + 1] == '*') {
                val close = text.indexOf("**", i + 2)
                if (close > i + 2) {
                    val s = out.length
                    out.append(text.substring(i + 2, close))
                    out.setSpan(StyleSpan(Typeface.BOLD), s, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = close + 2
                    continue
                }
            }
            // Inline code `...`
            if (text[i] == '`') {
                val close = text.indexOf('`', i + 1)
                if (close > i + 1) {
                    val s = out.length
                    out.append(" ")
                    out.append(text.substring(i + 1, close))
                    out.append(" ")
                    val e = out.length
                    out.setSpan(TypefaceSpan("monospace"), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(BackgroundColorSpan(p.greenSoft), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(ForegroundColorSpan(p.green), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(RelativeSizeSpan(0.92f), s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = close + 1
                    continue
                }
            }
            out.append(text[i])
            i++
        }
        if (baseBold && out.length > segStart) {
            out.setSpan(StyleSpan(Typeface.BOLD), segStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /**
     * Pure, unit-testable relative age formatting for ISO-8601 release timestamps.
     */
    fun formatRelativeAge(
        iso: String,
        nowMs: Long,
        arabic: Boolean,
        arabicNumerals: Boolean = arabic,
    ): String {
        if (iso.isBlank()) return ""
        val published = runCatching { Instant.parse(iso) }.getOrNull() ?: return ""
        val now = Instant.ofEpochMilli(nowMs)
        val hours = ChronoUnit.HOURS.between(published, now).coerceAtLeast(0L)
        val days = ChronoUnit.DAYS.between(published, now).coerceAtLeast(0L)

        val raw = when {
            hours < 24L -> if (arabic) "اليوم" else "Today"
            days == 1L -> if (arabic) "أمس" else "Yesterday"
            days < 7L -> if (arabic) "منذ $days أيام" else "${days}d ago"
            days < 30L -> {
                val weeks = (days / 7L).coerceAtLeast(1L)
                if (arabic) {
                    if (weeks == 1L) "منذ أسبوع" else "منذ $weeks أسابيع"
                } else {
                    "${weeks}w ago"
                }
            }
            days < 365L -> {
                val months = (days / 30L).coerceAtLeast(1L)
                if (arabic) {
                    if (months == 1L) "منذ شهر" else "منذ $months أشهر"
                } else {
                    "${months}mo ago"
                }
            }
            else -> {
                val years = (days / 365L).coerceAtLeast(1L)
                if (arabic) {
                    if (years == 1L) "منذ سنة" else "منذ $years سنوات"
                } else {
                    "${years}y ago"
                }
            }
        }
        return NumeralFormatter.formatDigits(raw, arabicNumerals)
    }

    fun formatRelativeAge(ctx: Context, iso: String): String =
        formatRelativeAge(
            iso = iso,
            nowMs = System.currentTimeMillis(),
            arabic = SahlUi.isArabic(ctx),
            arabicNumerals = NumeralFormatter.useArabicNumerals(ctx),
        )

    fun formatSpeed(ctx: Context, bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        val kb = bytesPerSec / 1024.0
        val mb = kb / 1024.0
        val raw = when {
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB/s", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.0f KB/s", kb)
            else -> "$bytesPerSec B/s"
        }
        return NumeralFormatter.format(ctx, raw)
    }
}
