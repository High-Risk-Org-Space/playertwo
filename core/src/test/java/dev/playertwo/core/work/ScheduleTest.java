package dev.playertwo.core.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ScheduleTest {
    @Test
    void alwaysWorksAtAnyDayTime() {
        for (long t : new long[] {-24000, -1, 0, 6000, 12000, 18000, 23999, 48000}) {
            assertEquals(Schedule.Shift.WORK, Schedule.ALWAYS.at(t));
        }
    }

    @Test
    void dayScheduleMatchesExactShiftBoundaries() {
        assertEquals(Schedule.Shift.WORK, Schedule.DAY.at(0));
        assertEquals(Schedule.Shift.WORK, Schedule.DAY.at(10999));
        assertEquals(Schedule.Shift.REST, Schedule.DAY.at(11000));
        assertEquals(Schedule.Shift.REST, Schedule.DAY.at(12999));
        assertEquals(Schedule.Shift.SLEEP, Schedule.DAY.at(13000));
        assertEquals(Schedule.Shift.SLEEP, Schedule.DAY.at(22999));
        assertEquals(Schedule.Shift.REST, Schedule.DAY.at(23000));
        assertEquals(Schedule.Shift.REST, Schedule.DAY.at(23999));
    }

    @Test
    void nightScheduleIsShiftedHalfDayFromDay() {
        assertEquals(Schedule.Shift.REST, Schedule.NIGHT.at(0));
        assertEquals(Schedule.Shift.SLEEP, Schedule.NIGHT.at(1000));
        assertEquals(Schedule.Shift.SLEEP, Schedule.NIGHT.at(10999));
        assertEquals(Schedule.Shift.REST, Schedule.NIGHT.at(11000));
        assertEquals(Schedule.Shift.WORK, Schedule.NIGHT.at(12000));
        assertEquals(Schedule.Shift.WORK, Schedule.NIGHT.at(22999));
        assertEquals(Schedule.Shift.REST, Schedule.NIGHT.at(23000));
    }

    @Test
    void wrapsMultiDayAndNegativeDayTimes() {
        assertEquals(Schedule.DAY.at(0), Schedule.DAY.at(24000));
        assertEquals(Schedule.DAY.at(18000), Schedule.DAY.at(48000 + 18000));
        assertEquals(Schedule.DAY.at(23999), Schedule.DAY.at(-1));
        assertEquals(Schedule.DAY.at(12000), Schedule.DAY.at(-12000));
        assertEquals(Schedule.NIGHT.at(12000), Schedule.NIGHT.at(-12000));
    }
}
