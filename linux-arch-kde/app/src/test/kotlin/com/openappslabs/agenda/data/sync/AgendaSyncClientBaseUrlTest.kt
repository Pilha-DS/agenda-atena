/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 *
 * Agenda is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 */

package com.openappslabs.agenda.data.sync

import kotlin.test.Test
import kotlin.test.assertEquals

class AgendaSyncClientBaseUrlTest {

    @Test
    fun `keeps a plain loopback url`() {
        assertEquals(
            "http://127.0.0.1:18765",
            AgendaSyncClient.baseUrl("http://127.0.0.1:18765")
        )
    }

    @Test
    fun `adds the scheme a person would omit`() {
        assertEquals(
            "http://192.168.15.22:18766",
            AgendaSyncClient.baseUrl("192.168.15.22:18766/")
        )
        assertEquals(
            "https://sync.rootware.uk",
            AgendaSyncClient.baseUrl("sync.rootware.uk")
        )
    }

    @Test
    fun `drops a pasted events endpoint`() {
        assertEquals(
            "https://sync.rootware.uk",
            AgendaSyncClient.baseUrl("https://sync.rootware.uk/api/v1/tools/agenda/sync")
        )
    }

    @Test
    fun `drops a pasted timers endpoint`() {
        assertEquals(
            "http://127.0.0.1:18765",
            AgendaSyncClient.baseUrl("http://127.0.0.1:18765/api/v1/tools/agenda/timers/sync")
        )
    }

    @Test
    fun `drops a pasted daemon route`() {
        assertEquals(
            "http://127.0.0.1:18765",
            AgendaSyncClient.baseUrl("http://127.0.0.1:18765/v1/setup")
        )
    }

    @Test
    fun `keeps a path prefix the server needs`() {
        assertEquals(
            "https://example.com/atena",
            AgendaSyncClient.baseUrl("https://example.com/atena/api/v1/tools/agenda/sync")
        )
    }

    @Test
    fun `empty stays empty`() {
        assertEquals("", AgendaSyncClient.baseUrl("   "))
    }
}
