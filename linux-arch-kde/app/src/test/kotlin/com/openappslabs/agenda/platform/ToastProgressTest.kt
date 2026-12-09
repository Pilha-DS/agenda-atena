/*
 * Copyright (c) 2026 Open Apps Labs
 *
 * This file is part of Agenda
 *
 * Agenda is free software: you can redistribute it and/or modify it under the terms of the
 * GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 */

package com.openappslabs.agenda.platform

import kotlin.test.Test
import kotlin.test.assertEquals

class ToastProgressTest {

    private val duration = 2_000L

    @Test
    fun starts_full() {
        assertEquals(1f, toastProgressFromRemaining(duration, duration))
    }

    @Test
    fun shrinks_as_the_remaining_time_drops() {
        assertEquals(0.75f, toastProgressFromRemaining(1_500, duration))
        assertEquals(0.5f, toastProgressFromRemaining(1_000, duration))
        assertEquals(0.25f, toastProgressFromRemaining(500, duration))
    }

    @Test
    fun ends_empty_and_never_goes_below_zero() {
        assertEquals(0f, toastProgressFromRemaining(0, duration))
        assertEquals(0f, toastProgressFromRemaining(-5_000, duration))
    }

    @Test
    fun a_zero_duration_is_never_full() {
        assertEquals(0f, toastProgressFromRemaining(0, 0L))
    }

    @Test
    fun time_runs_while_the_pointer_is_away() {
        assertEquals(1_500L, advanceRemaining(2_000, 500, hovered = false))
    }

    @Test
    fun time_freezes_while_the_pointer_is_over_the_card() {
        var remaining = 2_000L
        repeat(40) {
            remaining = advanceRemaining(remaining, 50, hovered = true)
        }
        assertEquals(2_000L, remaining)
        // And it resumes from exactly where it stopped.
        assertEquals(1_950L, advanceRemaining(remaining, 50, hovered = false))
    }

    @Test
    fun a_delayed_tick_shortens_instead_of_stretching_the_toast() {
        assertEquals(0L, advanceRemaining(100, 5_000, hovered = false))
    }

    @Test
    fun a_clock_that_went_backwards_does_not_add_time() {
        assertEquals(1_000L, advanceRemaining(1_000, -500, hovered = false))
    }
}
