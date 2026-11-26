/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 *
 * Agenda is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 */

package com.openappslabs.agenda.platform

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertTrue

class ToastHeaderColorTest {

    @Test
    fun dark_scheme_gets_a_darker_header() {
        val body = Color(0xFF292C30)
        assertTrue(headerColor(body).luminance() < body.luminance())
    }

    @Test
    fun light_scheme_gets_a_darker_header() {
        val body = Color(0xFFEFF0F1)
        assertTrue(headerColor(body).luminance() < body.luminance())
    }

    @Test
    fun header_stays_visible_instead_of_turning_black() {
        val header = headerColor(Color(0xFF292C30))
        assertTrue(header.luminance() > 0f)
    }
}
