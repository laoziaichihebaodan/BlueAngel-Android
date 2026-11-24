package com.bluebank.blueangel.ui

import android.content.res.ColorStateList
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.bluebank.blueangel.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Semantic colour of a status pill / message box. */
enum class Tone(val foreground: Int, val container: Int) {
    OK(R.color.ba_status_ok, R.color.ba_status_ok_container),
    WARN(R.color.ba_status_warn, R.color.ba_status_warn_container),
    OFF(R.color.ba_status_off, R.color.ba_status_off_container),
    ERROR(R.color.ba_error, R.color.ba_error_container),
}

/** Style a TextView whose background is a tintable shape as a status pill / box. */
fun TextView.applyTone(tone: Tone) {
    val foreground = ContextCompat.getColor(context, tone.foreground)
    backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(context, tone.container))
    setTextColor(foreground)
    TextViewCompat.setCompoundDrawableTintList(this, ColorStateList.valueOf(foreground))
}

object Formats {
    /** Local wall-clock time for on-screen display. */
    fun dateTime(unixSeconds: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(unixSeconds * 1000L))

    /** "1 小时 5 分" style duration for uptime and drift. */
    fun duration(seconds: Long): String {
        val s = kotlin.math.abs(seconds)
        return when {
            s < 60 -> "$s 秒"
            s < 3600 -> "${s / 60} 分 ${s % 60} 秒"
            s < 86400 -> "${s / 3600} 小时 ${s % 3600 / 60} 分"
            else -> "${s / 86400} 天 ${s % 86400 / 3600} 小时"
        }
    }

    fun fileSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "%.2f MB".format(bytes / 1024.0 / 1024.0)
    }
}
