/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 *
 * Agenda is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * Agenda is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with Agenda.
 * If not, see <https://www.gnu.org/licenses/>.
 */

package com.openappslabs.agenda.data.holiday

import com.openappslabs.agenda.data.model.HolidayDraft
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalDate

/**
 * BrasilAPI holidays, one request per year:
 * `GET https://brasilapi.com.br/api/feriados/v1/2026`.
 *
 * The response is a flat array of `{date, name, type, weekday}`; only the date
 * and the name matter here. The call is blocking on purpose: the caller is
 * already on an IO thread (the monthly thread or the settings button).
 */
class HolidayApi(
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
) {

    fun fetchYear(year: Int): List<HolidayDraft> {
        val request = HttpRequest.newBuilder(URI.create("$BASE_URL/$year"))
            .timeout(Duration.ofSeconds(30))
            .header("Accept", "application/json")
            .GET()
            .build()
        val response = try {
            http.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (error: Exception) {
            throw HolidayException("could not reach BrasilAPI: ${error.message}", error)
        }
        if (response.statusCode() != 200) {
            throw HolidayException("BrasilAPI answered HTTP ${response.statusCode()}")
        }
        val entries = try {
            JSON.decodeFromString<List<BrasilApiHoliday>>(response.body())
        } catch (error: Exception) {
            throw HolidayException("could not read BrasilAPI response: ${error.message}", error)
        }
        return entries.mapNotNull { entry ->
            val date = runCatching { LocalDate.parse(entry.date) }.getOrNull() ?: return@mapNotNull null
            val name = entry.name.trim()
            if (name.isEmpty()) null else HolidayDraft(date = date, name = name)
        }
    }

    @Serializable
    private data class BrasilApiHoliday(
        val date: String = "",
        val name: String = "",
        val type: String = "",
        val weekday: String = ""
    )

    private companion object {
        const val BASE_URL = "https://brasilapi.com.br/api/feriados/v1"
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

class HolidayException(message: String, cause: Throwable? = null) : Exception(message, cause)
