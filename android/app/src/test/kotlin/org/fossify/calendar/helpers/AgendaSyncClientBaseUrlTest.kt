/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 */

package org.fossify.calendar.helpers

import org.junit.Assert.assertEquals
import org.junit.Test

class AgendaSyncClientBaseUrlTest {

    @Test
    fun keepsAPlainUrl() {
        assertEquals("http://127.0.0.1:18765", AgendaSyncClient.baseUrl("http://127.0.0.1:18765"))
    }

    @Test
    fun addsTheSchemePeopleOmit() {
        assertEquals("http://192.168.15.22:18766", AgendaSyncClient.baseUrl("192.168.15.22:18766/"))
        assertEquals("https://sync.rootware.uk", AgendaSyncClient.baseUrl("sync.rootware.uk"))
    }

    @Test
    fun dropsAPastedEventsEndpoint() {
        assertEquals(
            "https://sync.rootware.uk",
            AgendaSyncClient.baseUrl("https://sync.rootware.uk/api/v1/tools/agenda/sync")
        )
    }

    @Test
    fun dropsAPastedTimersEndpoint() {
        assertEquals(
            "http://127.0.0.1:18765",
            AgendaSyncClient.baseUrl("http://127.0.0.1:18765/api/v1/tools/agenda/timers/sync")
        )
    }

    @Test
    fun dropsAPastedDaemonRoute() {
        assertEquals(
            "http://127.0.0.1:18765",
            AgendaSyncClient.baseUrl("http://127.0.0.1:18765/v1/setup")
        )
    }

    @Test
    fun keepsAPathPrefixTheServerNeeds() {
        assertEquals(
            "https://example.com/atena",
            AgendaSyncClient.baseUrl("https://example.com/atena/api/v1/tools/agenda/sync")
        )
    }

    @Test
    fun emptyStaysEmpty() {
        assertEquals("", AgendaSyncClient.baseUrl("   "))
    }
}
