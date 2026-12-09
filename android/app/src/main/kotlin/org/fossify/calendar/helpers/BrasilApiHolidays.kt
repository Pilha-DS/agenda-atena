package org.fossify.calendar.helpers

import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * A holiday as the BrasilAPI returns it: the day (in the app's `yyyyMMdd`
 * code) and its name.
 */
data class BrasilApiHoliday(val dayCode: String, val title: String)

/**
 * `GET https://brasilapi.com.br/api/feriados/v1/{year}`.
 *
 * The response is a flat array of `{date, name, type, weekday}`. Only the date
 * and the name are used; `JSONArray` comes from Android itself, so this adds no
 * HTTP or JSON dependency.
 */
object BrasilApiHolidays {

    private const val BASE_URL = "https://brasilapi.com.br/api/feriados/v1"

    @Suppress("TooGenericExceptionCaught")
    fun fetchYear(year: Int): List<BrasilApiHoliday> {
        val connection = (URL("$BASE_URL/$year").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 30_000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
        }
        try {
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK) {
                throw IOException("BrasilAPI answered HTTP $status")
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return parse(body)
        } finally {
            connection.disconnect()
        }
    }

    internal fun parse(body: String): List<BrasilApiHoliday> {
        val array = JSONArray(body)
        val holidays = ArrayList<BrasilApiHoliday>(array.length())
        for (index in 0 until array.length()) {
            val entry = array.optJSONObject(index) ?: continue
            val date = entry.optString("date")
            val name = entry.optString("name").trim()
            // "2026-01-01" -> "20260101"
            if (date.length != 10 || name.isEmpty()) continue
            holidays.add(BrasilApiHoliday(date.replace("-", ""), name))
        }
        return holidays.distinctBy { it.dayCode to it.title }
    }
}
