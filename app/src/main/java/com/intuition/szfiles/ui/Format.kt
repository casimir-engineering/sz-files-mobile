package com.intuition.szfiles.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.Formatter
import com.intuition.szfiles.core.AppGraph
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Short human formats used across the app (DESIGN.md § 10). */
object Fmt {
    private val ctx: Context get() = AppGraph.context

    fun size(bytes: Long): String = if (bytes < 0) "" else Formatter.formatShortFileSize(ctx, bytes)

    fun count(n: Int, one: String = "item", many: String = "items") = if (n == 1) "1 $one" else "%,d $many".format(n)

    /** "9:41", "Yesterday", "Tue", "3 Dec", "3 Dec 2024". */
    fun date(ms: Long): String {
        if (ms <= 0) return ""
        val now = Calendar.getInstance()
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        val days = daysBetween(c, now)
        return when {
            days == 0 -> DateFormat.getTimeFormat(ctx).format(Date(ms))
            days == 1 -> "Yesterday"
            days in 2..6 -> SimpleDateFormat("EEE", Locale.getDefault()).format(Date(ms))
            c.get(Calendar.YEAR) == now.get(Calendar.YEAR) -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(ms))
            else -> SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(ms))
        }
    }

    /** "3 Dec 2026, 14:02". */
    fun fullDate(ms: Long): String =
        if (ms <= 0) "" else SimpleDateFormat("d MMM yyyy, " + (if (DateFormat.is24HourFormat(ctx)) "HH:mm" else "h:mm a"), Locale.getDefault()).format(Date(ms))

    private fun daysBetween(a: Calendar, b: Calendar): Int {
        fun dayNum(c: Calendar) = (c.timeInMillis + c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET)) / 86_400_000L
        return (dayNum(b) - dayNum(a)).toInt()
    }
}
