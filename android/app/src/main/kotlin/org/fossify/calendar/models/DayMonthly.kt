package org.fossify.calendar.models

data class DayMonthly(
    val value: Int,
    val isThisMonth: Boolean,
    val isToday: Boolean,
    val code: String,
    val weekOfYear: Int,
    var dayEvents: ArrayList<Event>,
    var indexOnMonthView: Int,
    var isWeekend: Boolean,
    /** At least one event of the day belongs to the "Feriados" calendar. */
    var isHoliday: Boolean = false
)
