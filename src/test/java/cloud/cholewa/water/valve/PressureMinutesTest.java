package cloud.cholewa.water.valve;

import cloud.cholewa.water.valve.PressureMinutes.PressureMinute;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

//The pressure gathered by the minute for its history (HAS-618)
class PressureMinutesTest {

    private static final LocalDateTime MINUTE = LocalDateTime.of(2026, 12, 21, 10, 15);

    private final PressureMinutes sut = new PressureMinutes();

    //the minimum, the maximum and the average of the reports of a minute: a short fall stays in the minimum
    @Test
    void should_keep_the_minimum_the_maximum_and_the_average_of_a_minute() {
        sut.pressure(495.0, MINUTE.plusSeconds(1));
        sut.pressure(310.0, MINUTE.plusSeconds(30));
        sut.pressure(497.0, MINUTE.plusSeconds(59).plusNanos(999_999_000));

        assertThat(sut.takeEnded(MINUTE.plusMinutes(1)))
            .containsExactly(new PressureMinute(MINUTE, 310.0, 497.0, 434.0, 3));
    }

    //the running minute waits for its end; what was taken is gone
    @Test
    void should_take_only_the_ended_minutes_once_oldest_first() {
        sut.pressure(480.0, MINUTE.plusMinutes(1));
        sut.pressure(490.0, MINUTE);
        sut.pressure(500.0, MINUTE.plusMinutes(2).plusSeconds(5));

        assertThat(sut.takeEnded(MINUTE.plusMinutes(2).plusSeconds(30))).containsExactly(
            new PressureMinute(MINUTE, 490.0, 490.0, 490.0, 1),
            new PressureMinute(MINUTE.plusMinutes(1), 480.0, 480.0, 480.0, 1));
        assertThat(sut.takeEnded(MINUTE.plusMinutes(2).plusSeconds(40))).isEmpty();
        assertThat(sut.takeEnded(MINUTE.plusMinutes(3)))
            .containsExactly(new PressureMinute(MINUTE.plusMinutes(2), 500.0, 500.0, 500.0, 1));
    }

    //a minute without a report has nothing to take - missing is never 0
    @Test
    void should_take_nothing_without_a_report() {
        assertThat(sut.takeEnded(MINUTE)).isEmpty();
    }

    //the clock of the house goes back an hour in October: a minute after "now" is ended too, never merged with the
    //repeated hour
    @Test
    void should_take_a_minute_of_the_hour_before_the_clock_went_back() {
        final LocalDateTime beforeTheChange = LocalDateTime.of(2026, 10, 25, 2, 59);
        sut.pressure(495.0, beforeTheChange.plusSeconds(10));

        assertThat(sut.takeEnded(LocalDateTime.of(2026, 10, 25, 2, 0, 30)))
            .containsExactly(new PressureMinute(beforeTheChange, 495.0, 495.0, 495.0, 1));
    }

    //the last will and another valve forget what was gathered
    @Test
    void should_forget_what_was_gathered() {
        sut.pressure(495.0, MINUTE);
        sut.forget();

        assertThat(sut.takeEnded(MINUTE.plusMinutes(1))).isEmpty();
    }
}
