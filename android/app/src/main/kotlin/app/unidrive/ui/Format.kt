package app.unidrive.ui

import java.text.DateFormat
import java.util.Date

fun fmtBytes(n: Long): String {
    if (n < 1024) return "$n B"
    val units = listOf("KB", "MB", "GB", "TB")
    var v = n.toDouble()
    var i = -1
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return (if (v >= 100) "%.0f" else "%.1f").format(v) + " " + units[i]
}

fun fmtDate(epochSeconds: Double): String =
    if (epochSeconds <= 0) "" else DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date((epochSeconds * 1000).toLong()))
