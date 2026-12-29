package com.example.ui.components

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Copies message text to the Android system clipboard marked as sensitive content
 * (`EXTRA_IS_SENSITIVE`) so Android 13+ suppresses visual clipboard previews.
 */
object SensitiveClipboard {

    const val LEGACY_EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    fun copySensitiveText(context: Context, label: String, text: String): ClipData {
        val clip = ClipData.newPlainText(label, text).apply {
            description.extras = PersistableBundle().apply {
                val key = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ClipDescription.EXTRA_IS_SENSITIVE
                } else {
                    LEGACY_EXTRA_IS_SENSITIVE
                }
                putBoolean(key, true)
            }
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(clip)
        return clip
    }
}

object TimestampFormatter {

    fun formatMessageTime(epochMillis: Long, locale: Locale = Locale.getDefault()): String {
        val formatter = SimpleDateFormat("HH:mm", locale)
        return formatter.format(Date(epochMillis))
    }

    fun formatConversationListTime(
        epochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val msgCal = Calendar.getInstance().apply { timeInMillis = epochMillis }
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowEpochMillis }
        return when {
            isSameDay(msgCal, nowCal) -> SimpleDateFormat("HH:mm", locale).format(Date(epochMillis))
            isYesterday(msgCal, nowCal) -> "Yesterday"
            msgCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) ->
                SimpleDateFormat("MMM d", locale).format(Date(epochMillis))
            else -> SimpleDateFormat("MMM d, yyyy", locale).format(Date(epochMillis))
        }
    }

    fun formatDateSeparator(
        epochMillis: Long,
        nowEpochMillis: Long = System.currentTimeMillis(),
        locale: Locale = Locale.getDefault(),
    ): String {
        val msgCal = Calendar.getInstance().apply { timeInMillis = epochMillis }
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowEpochMillis }
        return when {
            isSameDay(msgCal, nowCal) -> "Today"
            isYesterday(msgCal, nowCal) -> "Yesterday"
            msgCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) ->
                SimpleDateFormat("EEEE, MMM d", locale).format(Date(epochMillis))
            else -> SimpleDateFormat("MMM d, yyyy", locale).format(Date(epochMillis))
        }
    }

    fun dayBucketKey(epochMillis: Long): Long {
        val cal = Calendar.getInstance().apply { timeInMillis = epochMillis }
        return cal.get(Calendar.YEAR) * 1000L + cal.get(Calendar.DAY_OF_YEAR)
    }

    private fun isSameDay(a: Calendar, b: Calendar): Boolean =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

    private fun isYesterday(candidate: Calendar, now: Calendar): Boolean {
        val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
        return isSameDay(candidate, yesterday)
    }
}
