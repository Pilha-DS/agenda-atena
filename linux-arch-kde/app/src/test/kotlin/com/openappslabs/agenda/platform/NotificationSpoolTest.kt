/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 *
 * Agenda is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 */

package com.openappslabs.agenda.platform

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.createFile
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotificationSpoolTest {

    private val dir: Path = Files.createTempDirectory("agenda-notify")

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun request(name: String, content: String, ageMillis: Long = 0): Path {
        val file = dir.resolve(name).createFile()
        file.writeText(content)
        if (ageMillis > 0) {
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() - ageMillis))
        }
        return file
    }

    @Test
    fun parses_id_timeout_and_actions() {
        val parsed = NotificationRequests.parse(
            "7.json",
            """
            {"id":7,"title":" Input needed ","body":"Responda","urgent":true,
             "timeoutMs":9000,"actions":[{"key":"default","label":"Open Cursor"}]}
            """.trimIndent()
        )

        assertEquals(7, parsed?.id)
        assertEquals("Input needed", parsed?.title)
        assertEquals(9_000, parsed?.timeoutMs)
        assertEquals(listOf(ToastAction("default", "Open Cursor")), parsed?.actions)
        assertTrue(parsed?.urgent == true)
    }

    @Test
    fun clamps_the_timeout_and_limits_the_buttons() {
        val parsed = NotificationRequests.parse(
            "1.json",
            """{"id":1,"title":"t","timeoutMs":999999,
                "actions":[{"key":"a","label":"A"},{"key":"b","label":"B"},
                           {"key":"c","label":"C"},{"key":"d","label":"D"}]}"""
        )

        assertEquals(30_000, parsed?.timeoutMs)
        assertEquals(listOf("a", "b", "c"), parsed?.actions?.map { it.key })
    }

    @Test
    fun ignores_other_files_empty_cards_and_broken_json() {
        assertNull(NotificationRequests.parse("1.req", "Título\ncorpo"))
        assertNull(NotificationRequests.parse("1.json", """{"id":1,"title":"  "}"""))
        assertNull(NotificationRequests.parse("1.json", "não é json"))
    }

    @Test
    fun drains_fresh_cards_and_removes_the_files() {
        val fresh = request("2.json", """{"id":2,"title":"Cursor","body":"Pronto"}""")
        val old = request(
            "3.json",
            """{"id":3,"title":"Antigo"}""",
            ageMillis = NotificationRequests.MAX_AGE_MS + 1_000
        )

        val notifications = NotificationSpool.drain(dir, System.currentTimeMillis())

        assertEquals(listOf(2L), notifications.map { it.id })
        assertFalse(Files.exists(fresh))
        assertFalse(Files.exists(old))
    }
}
