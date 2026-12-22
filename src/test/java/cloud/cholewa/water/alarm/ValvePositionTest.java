package cloud.cholewa.water.alarm;

import cloud.cholewa.water.command.ValveCommand;
import cloud.cholewa.water.command.ValveCommands;
import cloud.cholewa.water.database.repository.WaterValveCommandRepository;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

//Since when the valve is open or closed (HAS-619): the first report of a state, found when nothing else was seen before
//it; why it closed from the close command within its window
class ValvePositionTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 12, 22, 10, 0);

    private final WaterValveCommandRepository repository = mock(WaterValveCommandRepository.class);
    private final ValveCommands commands = mock(ValveCommands.class);
    private final ValvePosition sut = new ValvePosition(repository, commands);

    @Test
    void should_keep_the_first_report_of_a_state_and_whether_it_was_found() {
        assertThat(sut.current()).isEmpty();

        sut.state(false, T0);
        sut.state(false, T0.plusMinutes(1));
        assertThat(sut.current()).contains(new ValvePosition.Position(false, T0, true));

        sut.state(true, T0.plusMinutes(2));
        sut.state(true, T0.plusMinutes(3));
        sut.state(false, T0.plusMinutes(4));
        assertThat(sut.current()).contains(new ValvePosition.Position(false, T0.plusMinutes(4), false));
    }

    //the last will or another valve: the next report is found again
    @Test
    void should_forget_the_position() {
        sut.state(true, T0);
        sut.state(false, T0.plusMinutes(1));

        sut.forget();
        assertThat(sut.current()).isEmpty();

        sut.state(false, T0.plusMinutes(9));
        assertThat(sut.current()).contains(new ValvePosition.Position(false, T0.plusMinutes(9), true));
    }

    //the close command this pod sent - before the valve answered and its row was stored - is the cause at once
    @Test
    void should_name_the_close_command_sent_by_this_pod_without_reading_the_database() {
        when(commands.lastSent()).thenReturn(Optional.of(new ValveCommand(null, false, "dashboard", T0.minusSeconds(2))));

        sut.cause(T0).as(StepVerifier::create)
            .expectNext(new ValvePosition.Cause("dashboard", true))
            .verifyComplete();
        verify(repository, never()).findCloseSource(any(), any());
    }

    //an open command, or a close sent outside the window, names nothing - the database is read
    @Test
    void should_read_the_database_when_the_command_sent_does_not_answer_the_closing() {
        when(repository.findCloseSource(T0.minusSeconds(60), T0)).thenReturn(Mono.empty());
        when(commands.lastSent()).thenReturn(Optional.of(new ValveCommand(null, true, "dashboard", T0.minusSeconds(2))));
        sut.cause(T0).as(StepVerifier::create).expectNext(ValvePosition.Cause.NOT_COMMANDED).verifyComplete();

        when(commands.lastSent()).thenReturn(Optional.of(new ValveCommand(null, false, "rule", T0.minusSeconds(61))));
        sut.cause(T0).as(StepVerifier::create).expectNext(ValvePosition.Cause.NOT_COMMANDED).verifyComplete();
    }

    @Test
    void should_name_the_source_of_a_close_command_within_its_window() {
        when(repository.findCloseSource(T0.minusSeconds(60), T0)).thenReturn(Mono.just("rule"));

        sut.cause(T0).as(StepVerifier::create)
            .expectNext(new ValvePosition.Cause("rule", true))
            .verifyComplete();
    }

    @Test
    void should_say_not_commanded_when_no_close_command_was_sent() {
        when(repository.findCloseSource(T0.minusSeconds(60), T0)).thenReturn(Mono.empty());

        sut.cause(T0).as(StepVerifier::create)
            .expectNext(ValvePosition.Cause.NOT_COMMANDED)
            .verifyComplete();
    }

    //a read that fails or hangs is a cause not known
    @Test
    void should_say_not_read_when_the_commands_cannot_be_read() {
        when(repository.findCloseSource(T0.minusSeconds(60), T0)).thenReturn(Mono.never());

        StepVerifier.withVirtualTime(() -> sut.cause(T0))
            .expectSubscription()
            .thenAwait(Duration.ofSeconds(10))
            .expectNext(ValvePosition.Cause.NOT_READ)
            .verifyComplete();
    }
}
