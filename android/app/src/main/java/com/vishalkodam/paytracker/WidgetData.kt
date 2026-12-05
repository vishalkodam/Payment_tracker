package com.vishalkodam.paytracker

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** One upcoming payment, as published by the web app. */
data class Payment(val name: String, val amount: Double, val due: LocalDate, val remindDays: Int) {
    val daysLeft: Long get() = ChronoUnit.DAYS.between(LocalDate.now(), due)
    val isSoon: Boolean get() = daysLeft <= remindDays
}

data class Summary(val monthTotal: Double, val payments: List<Payment>)

/** Reads the widget summary that the web app keeps at Firestore widgets/{code}. */
object WidgetData {
    const val TRACKER_URL = "https://vishalkodam.github.io/Payment_tracker/"
    private const val PROJECT = "payment-tracker-360c8"
    private const val API_KEY = "AIzaSyA37IxOsXhroZZudyWpQqBvSAgo2S427pQ"
    private const val PREFS = "paytracker"

    class BadCode : Exception("That code wasn't found. Check it on the website and try again.")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun normalize(raw: String): String = raw.uppercase(Locale.US).filter { it.isLetterOrDigit() }

    fun code(ctx: Context): String? = prefs(ctx).getString("code", null)

    fun cached(ctx: Context): Summary? = prefs(ctx).getString("json", null)?.let { runCatching { parse(it) }.getOrNull() }

    fun fetchedAt(ctx: Context): Long = prefs(ctx).getLong("fetchedAt", 0L)

    fun disconnect(ctx: Context) {
        prefs(ctx).edit().clear().apply()
    }

    /** Downloads the summary for [code] (blocking; call off the main thread) and caches it. */
    fun refresh(ctx: Context, code: String = code(ctx) ?: throw BadCode()): Summary {
        val id = URLEncoder.encode(normalize(code), "UTF-8")
        val url = URL("https://firestore.googleapis.com/v1/projects/$PROJECT/databases/(default)/documents/widgets/$id?key=$API_KEY")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        try {
            val status = conn.responseCode
            if (status == 404 || status == 403) throw BadCode()
            if (status !in 200..299) throw Exception("Server error ($status). Try again later.")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body).getJSONObject("fields").getJSONObject("json").getString("stringValue")
            val summary = parse(json)
            prefs(ctx).edit()
                .putString("code", normalize(code))
                .putString("json", json)
                .putLong("fetchedAt", System.currentTimeMillis())
                .apply()
            return summary
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(json: String): Summary {
        val o = JSONObject(json)
        val arr = o.optJSONArray("items")
        val list = mutableListOf<Payment>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val it = arr.getJSONObject(i)
                val due = runCatching { LocalDate.parse(it.getString("d")) }.getOrNull() ?: continue
                list += Payment(it.optString("n", "Payment"), it.optDouble("a", 0.0), due, it.optInt("r", 3))
            }
        }
        return Summary(o.optDouble("month", 0.0), list.sortedBy { it.due })
    }

    fun money(v: Double): String = NumberFormat.getCurrencyInstance(Locale.US).format(v)

    fun shortDate(d: LocalDate): String = d.format(DateTimeFormatter.ofPattern("MMM d", Locale.US))

    fun whenText(p: Payment): String = when {
        p.daysLeft < 0 -> "Overdue"
        p.daysLeft == 0L -> "Today"
        p.daysLeft == 1L -> "Tomorrow"
        else -> "${p.daysLeft} days"
    }
}
