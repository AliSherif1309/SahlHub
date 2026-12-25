package com.sahl.hub

import android.content.Context

/**
 * Formats ASCII/Eastern-Arabic digits consistently across Sahl Hub (`123` vs `١٢٣`).
 */
object NumeralFormatter {
    private const val EASTERN = "٠١٢٣٤٥٦٧٨٩"

    fun useArabicNumerals(ctx: Context): Boolean = when (SahlUi.numeralPref(ctx)) {
        "arabic" -> true
        "western" -> false
        else -> SahlUi.isArabic(ctx)
    }

    fun formatDigits(input: String, arabicNumerals: Boolean): String {
        if (input.isEmpty()) return input
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when {
                arabicNumerals && ch in '0'..'9' -> sb.append(EASTERN[ch - '0'])
                !arabicNumerals && ch in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun format(ctx: Context, input: String): String =
        formatDigits(input, useArabicNumerals(ctx))

    fun formatInt(ctx: Context, value: Int): String =
        formatDigits(value.toString(), useArabicNumerals(ctx))
}
