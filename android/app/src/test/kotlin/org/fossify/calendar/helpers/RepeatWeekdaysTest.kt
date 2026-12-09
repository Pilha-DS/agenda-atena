package org.fossify.calendar.helpers

import org.fossify.calendar.extensions.isTsOnProperDay
import org.fossify.calendar.extensions.seconds
import org.fossify.calendar.models.Event
import org.joda.time.DateTime
import org.joda.time.DateTimeConstants
import org.joda.time.DateTimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Weekly repetition can target several days of the week ("seg, qua, sex").
 * The event stores the chosen days as a bitmask in repeat_rule and the
 * occurrence walker steps one day at a time, so every checked day has to be
 * produced, not only the weekday of the first occurrence.
 */
class RepeatWeekdaysTest {

    private fun weeklyEvent(start: DateTime, repeatRule: Int): Event {
        return Event(
            id = 1L,
            startTS = start.seconds(),
            endTS = start.plusHours(1).seconds(),
            title = "Aula",
            repeatInterval = WEEK,
            repeatRule = repeatRule,
            repeatLimit = 0L,
        )
    }

    private fun dayBit(dayOfWeek: Int) = 1 shl (dayOfWeek - 1)

    /** Same stepping as EventsHelper.getEventsRepeatingTillDateOrForever(). */
    private fun collectWeekdays(event: Event, daysToWalk: Int): List<Int> {
        val original = event.copy()
        val days = ArrayList<Int>()
        repeat(daysToWalk) {
            if (event.startTS.isTsOnProperDay(event)) {
                days.add(Formatter.getDateTimeFromTS(event.startTS).dayOfWeek)
            }
            event.addIntervalTime(original)
        }
        return days
    }

    @Test
    fun mondayWednesdayFridayProducesThoseThreeDaysEveryWeek() {
        val monday = DateTime(2026, 11, 30, 9, 0, DateTimeZone.UTC)
        val rule = dayBit(DateTimeConstants.MONDAY) or
            dayBit(DateTimeConstants.WEDNESDAY) or
            dayBit(DateTimeConstants.FRIDAY)

        val days = collectWeekdays(weeklyEvent(monday, rule), 14)

        assertEquals(
            listOf(
                DateTimeConstants.MONDAY,
                DateTimeConstants.WEDNESDAY,
                DateTimeConstants.FRIDAY,
                DateTimeConstants.MONDAY,
                DateTimeConstants.WEDNESDAY,
                DateTimeConstants.FRIDAY,
            ),
            days
        )
    }

    @Test
    fun eventStartingOnAnUncheckedDaySkipsThatDay() {
        val sunday = DateTime(2026, 11, 29, 9, 0, DateTimeZone.UTC)
        val rule = dayBit(DateTimeConstants.TUESDAY) or dayBit(DateTimeConstants.THURSDAY)

        val days = collectWeekdays(weeklyEvent(sunday, rule), 7)

        assertEquals(listOf(DateTimeConstants.TUESDAY, DateTimeConstants.THURSDAY), days)
    }

    @Test
    fun singleDayMaskStillRepeatsOnceAWeek() {
        val saturday = DateTime(2026, 11, 28, 9, 0, DateTimeZone.UTC)
        val days = collectWeekdays(weeklyEvent(saturday, dayBit(DateTimeConstants.SATURDAY)), 21)

        assertEquals(
            listOf(DateTimeConstants.SATURDAY, DateTimeConstants.SATURDAY, DateTimeConstants.SATURDAY),
            days
        )
    }
}
