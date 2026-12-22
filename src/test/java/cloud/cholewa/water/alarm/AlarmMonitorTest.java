package cloud.cholewa.water.alarm;

import cloud.cholewa.commons.notification.NotificationPublisher;
import cloud.cholewa.shelly.model.BooleanStatus;
import cloud.cholewa.shelly.model.NumberStatus;
import cloud.cholewa.shelly.model.ObjectStatus;
import cloud.cholewa.water.command.ValveCommandService;
import cloud.cholewa.water.command.ValveCommands;
import cloud.cholewa.water.database.model.WaterAlertEntity;
import cloud.cholewa.water.database.repository.WaterAlertRepository;
import cloud.cholewa.water.database.repository.WaterValveCommandRepository;
import cloud.cholewa.water.infrastructure.error.ValveException;
import cloud.cholewa.water.model.ValveCommandReply;
import cloud.cholewa.water.presence.PresenceClient;
import cloud.cholewa.water.presence.ResidentPresence;
import cloud.cholewa.water.registry.ValveRegistry;
import cloud.cholewa.water.registry.WaterValve;
import cloud.cholewa.water.softener.SoftenerTracker;
import cloud.cholewa.water.valve.ValveProperties;
import cloud.cholewa.water.valve.ValveTracker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

//The monitor of the alarms (HAS-319, HAS-320, HAS-619): the open episodes read before anything is decided, a failing publish swallowed and
//tried again, the rows stored, every pass bounded
class AlarmMonitorTest {

    private static final ZoneId HOUSE = ZoneId.of("Europe/Warsaw");
    //10:00 in the house
    private static final Instant START = Instant.parse("2026-11-05T09:00:00Z");
    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 5, 10, 0);
    private static final AlarmProperties PROPERTIES = new AlarmProperties(100.0, Duration.ofMinutes(5),
        Duration.ofMinutes(5), 3.0, Duration.ofMinutes(5), Duration.ofHours(1));
    private static final FlowProperties FLOW = new FlowProperties(25.0, Duration.ofMinutes(3), Duration.ofMinutes(1),
        Duration.ofMinutes(30), 0.5, Duration.ofMinutes(2), false);
    private static final FlowProperties CLOSING = new FlowProperties(25.0, Duration.ofMinutes(3), Duration.ofMinutes(1),
        Duration.ofMinutes(30), 0.5, Duration.ofMinutes(2), true);
    private static final ValveProperties VALVE = new ValveProperties(Duration.ofMinutes(5));

    private final AtomicReference<Instant> now = new AtomicReference<>(START);
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return HOUSE;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };
    private final ValveRegistry registry = mock(ValveRegistry.class);
    private final FlowTrack flowTrack = new FlowTrack(FLOW, VALVE);
    private final WaterValveCommandRepository commands = mock(WaterValveCommandRepository.class);
    private final ValvePosition valvePosition = new ValvePosition(commands, new ValveCommands(commands));
    private final ValveTracker tracker = new ValveTracker(clock, flowTrack, valvePosition);
    private final PresenceClient presenceClient = mock(PresenceClient.class);
    private final SoftenerTracker softenerTracker = new SoftenerTracker();
    private final ValveCommandService commandService = mock(ValveCommandService.class);
    private final WaterAlertRepository repository = mock(WaterAlertRepository.class);
    private final NotificationPublisher publisher = mock(NotificationPublisher.class);
    private AlarmMonitor sut;

    @BeforeEach
    void setUp() {
        when(registry.current()).thenReturn(Optional.of(new WaterValve(139L, "neowatervalve-a1b2c3d4e5f6", "192.0.2.15")));
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.empty());
        when(repository.save(any())).thenAnswer(call -> Mono.just(call.<WaterAlertEntity>getArgument(0).withId(5L)));
        when(publisher.publishAlert(anyString())).thenReturn(Mono.empty());
        when(publisher.publishReminder(anyString())).thenReturn(Mono.empty());
        when(publisher.publishInfo(anyString())).thenReturn(Mono.empty());
        when(presenceClient.residents()).thenAnswer(call -> Mono.just(List.of(
            new ResidentPresence("Alex", true, T0.minusDays(1), LocalDateTime.now(clock)))));
        sut = monitor(FLOW);
    }

    private AlarmMonitor monitor(final FlowProperties flow) {
        return new AlarmMonitor(registry, tracker, valvePosition, flowTrack, presenceClient, softenerTracker, commandService,
            repository, publisher, PROPERTIES, flow, VALVE, clock);
    }

    //close-on-alarm (HAS-321): the first alert of a continuous flow closes the valve and says so - once an episode,
    //an alert sent again keeps its words and commands nothing
    @Test
    void should_close_the_valve_at_the_alert_of_a_continuous_flow_when_asked() {
        sut = monitor(CLOSING);
        when(commandService.command("close", "rule")).thenReturn(Mono.just(new ValveCommandReply("close", "rule", T0)));
        when(publisher.publishAlert(anyString()))
            .thenReturn(Mono.error(new IllegalStateException("broker down")))
            .thenReturn(Mono.empty());

        passesWithFlow(0.002, 0, 31);

        verify(commandService, times(1)).command("close", "rule");
        verify(publisher).publishAlert("Continuous water flow: running without a pause since 10:00 (30 min), "
            + "2 l/min now. The valve was told to close.");
        verify(publisher).publishAlert("Continuous water flow: running without a pause since 10:00 (31 min), "
            + "2 l/min now. The valve was told to close.");
    }

    //the end of an episode the rule closed says the valve stays closed
    @Test
    void should_say_the_valve_stays_closed_when_the_flow_it_stopped_ends() {
        sut = monitor(CLOSING);
        when(commandService.command("close", "rule")).thenReturn(Mono.just(new ValveCommandReply("close", "rule", T0)));

        passesWithFlow(0.002, 0, 30);
        passesWithFlow(0.0, 31, 33);

        verify(publisher).publishInfo("Continuous water flow over: it ran from 10:00 to 10:31 (31 min), at most "
            + "2 l/min. The valve stays closed until it is opened.");
    }

    //an episode read back after a restart had its first alert - and its closing - in the pod before
    @Test
    void should_not_close_the_valve_again_for_an_episode_of_before_a_restart() {
        sut = monitor(CLOSING);
        when(repository.findByClosedAtIsNull())
            .thenReturn(Flux.just(new WaterAlertEntity(3L, "continuous flow", T0, null, null)));

        passesWithFlow(0.002, 0, 2);

        verify(publisher).publishAlert(anyString());
        verify(commandService, never()).command(anyString(), anyString());
    }

    //a valve that did not take the command: the alert says why
    @Test
    void should_say_when_the_valve_could_not_be_closed() {
        sut = monitor(CLOSING);
        when(commandService.command("close", "rule")).thenReturn(Mono.error(ValveException.deviceFailed(null)));
        when(presenceClient.residents()).thenAnswer(call -> Mono.just(List.of(
            new ResidentPresence("Alex", false, T0.minusHours(1), LocalDateTime.now(clock)))));

        passesWithFlow(0.004, 0, 2);

        verify(publisher).publishAlert("Water running while nobody is at home: 4 l/min since 10:00 (2 min), "
            + "the house empty since 10:00. The valve could not be closed: The water valve did not answer the command.");
    }

    //a high flow never closes the valve - a bath; and close-on-alarm off (the default) closes nothing
    @Test
    void should_never_close_the_valve_for_a_high_flow_or_while_close_on_alarm_is_off() {
        sut = monitor(CLOSING);
        passesWithFlow(0.03, 0, 3);
        verify(publisher).publishAlert(anyString());

        sut = monitor(FLOW);
        flowTrack.forget();
        passesWithFlow(0.002, 10, 41);

        verify(commandService, never()).command(anyString(), anyString());
    }

    //water running in a house empty for two minutes: the alert, with the flow the valve reports
    @Test
    void should_alert_a_flow_while_the_house_is_empty() {
        when(presenceClient.residents()).thenAnswer(call -> Mono.just(List.of(
            new ResidentPresence("Alex", false, T0.minusHours(1), LocalDateTime.now(clock)))));

        passesWithFlow(0.004, 0, 2);

        verify(publisher).publishAlert("Water running while nobody is at home: 4 l/min since 10:00 (2 min), "
            + "the house empty since 10:00.");
        assertThat(sut.current().open()).containsKey(Alarm.EMPTY_HOUSE_FLOW);
    }

    //presence-service that cannot be read is not known - never empty: no alarm of the empty house
    @Test
    void should_raise_no_alarm_of_the_empty_house_while_presence_service_is_not_read() {
        when(presenceClient.residents()).thenReturn(Mono.error(new IllegalStateException("presence-service answered 503")));

        passesWithFlow(0.004, 0, 10);

        verify(publisher, never()).publishAlert(anyString());
        assertThat(sut.house()).isEqualTo(House.UNKNOWN);
    }

    //a presence-service that never answers is cut off and read as not known; the pass goes on
    @Test
    void should_cut_off_a_presence_service_that_never_answers() {
        when(presenceClient.residents()).thenReturn(Mono.never());

        StepVerifier.withVirtualTime(sut::check)
            .expectSubscription()
            .thenAwait(AlarmMonitor.PRESENCE_TIMEOUT)
            .verifyComplete();
        assertThat(sut.house()).isEqualTo(House.UNKNOWN);
    }

    //the rate not fresh - published on a change only - and the counter fresh: the litres of its last minute are the
    //flow, and a flow above zero for half an hour is continuous
    @Test
    void should_take_the_last_minute_of_the_counter_while_the_rate_is_not_fresh() {
        for (int minute = 0; minute <= 30; minute++) {
            at(minute);
            tracker.report(200, ObjectStatus.builder()
                .value(Map.of("counter", Map.of("total", 62.0 + minute, "by_minute", List.of(2.5, 2.5, 2.5)))).build());
            sut.check().as(StepVerifier::create).verifyComplete();
        }

        verify(publisher).publishAlert(
            "Continuous water flow: running without a pause since 10:00 (30 min), 2.5 l/min now.");
    }

    //closed by the dashboard at 10:03: the next pass alerts with the source of the command sent within its window, the
    //commands read once - not while the alert is told; open again at 10:20: the info
    @Test
    void should_alert_the_valve_closed_by_a_command_and_tell_its_return() {
        when(commands.findCloseSource(T0.plusMinutes(3).minus(Duration.ofSeconds(60)), T0.plusMinutes(3)))
            .thenReturn(Mono.just("dashboard"));

        passWithValve(true, 0);
        passWithValve(false, 3);
        passWithValve(false, 4);
        passWithValve(true, 20);

        verify(publisher).publishAlert("Water valve closed: since 10:03 (0 min), by a command of the dashboard"
            + " - the water of the house is cut off.");
        verify(publisher).publishInfo("Water valve open again: closed from 10:03 to 10:20 (17 min).");
        verify(commands, times(1)).findCloseSource(any(), any());
        assertThat(sut.current().open()).doesNotContainKey(Alarm.VALVE_CLOSED);
    }

    //the valve already closed at its first report: found closed; a failed read of the commands says the cause is not known
    @Test
    void should_alert_a_valve_found_closed_when_the_commands_are_not_read() {
        when(commands.findCloseSource(any(), any())).thenReturn(Mono.error(new IllegalStateException("database down")));

        passWithValve(false, 2);

        verify(publisher).publishAlert("Water valve found closed: since 10:02 (0 min), why is not known - the commands of"
            + " the valve could not be read - the water of the house is cut off.");
        assertThat(sut.current().open().get(Alarm.VALVE_CLOSED).id()).isEqualTo(5L);
    }

    //a state not fresh reads no command and decides nothing
    @Test
    void should_read_no_command_while_the_state_of_the_valve_is_not_fresh() {
        at(0);
        tracker.report(200, BooleanStatus.builder().value(false).build());
        passesWithPressure(490.0, 6, 7);

        verify(commands, never()).findCloseSource(any(), any());
        verify(publisher, never()).publishAlert(anyString());
    }

    //no mains water for five minutes: one alert, stored as told
    @Test
    void should_alert_publish_and_store() {
        passesWithPressure(40.0, 0, 5);

        verify(publisher).publishAlert(
            "No mains water: the pressure at the water valve is 0.4 bar since 10:00 (5 min), below 1 bar.");
        assertThat(sut.current().open()).containsEntry(Alarm.NO_MAINS, new WaterAlertEntity(5L, "no mains", T0,
            T0.plusMinutes(5), null));
        assertThat(sut.current().unsaved()).isEmpty();
    }

    //a publish that fails neither fails the pass nor counts as told: the alert again with the next pass
    @Test
    void should_swallow_a_failing_publish_and_try_it_again() {
        when(publisher.publishAlert(anyString()))
            .thenReturn(Mono.error(new IllegalStateException("broker down")))
            .thenReturn(Mono.empty());

        passesWithPressure(40.0, 0, 5);
        assertThat(sut.current().open().get(Alarm.NO_MAINS).lastToldAt()).isNull();

        passesWithPressure(40.0, 6, 6);
        verify(publisher, times(2)).publishAlert(anyString());
        assertThat(sut.current().open().get(Alarm.NO_MAINS).lastToldAt()).isEqualTo(T0.plusMinutes(6));
    }

    //a publish that never answers is cut off, the pass completes within its bound
    @Test
    void should_cut_off_a_publish_that_never_answers() {
        when(publisher.publishAlert(anyString())).thenReturn(Mono.never());
        passesWithPressure(40.0, 0, 4);
        at(5);
        tracker.report(201, NumberStatus.builder().value(40.0).build());

        StepVerifier.withVirtualTime(sut::check)
            .expectSubscription()
            .thenAwait(AlarmMonitor.NOTICE_TIMEOUT)
            .verifyComplete();
        assertThat(sut.current().open().get(Alarm.NO_MAINS).lastToldAt()).isNull();
    }

    //after a restart an open, told alarm is taken up - not alerted again
    @Test
    void should_take_up_the_open_alarms_after_a_restart() {
        when(repository.findByClosedAtIsNull())
            .thenReturn(Flux.just(new WaterAlertEntity(3L, "no mains", T0, T0.plusMinutes(5), null)));

        passesWithPressure(40.0, 10, 12);

        verify(publisher, never()).publishAlert(anyString());
        assertThat(sut.current().open().get(Alarm.NO_MAINS).id()).isEqualTo(3L);
    }

    //nothing is decided before the open episodes were read
    @Test
    void should_decide_nothing_before_the_open_alarms_are_read() {
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.error(new IllegalStateException("database down")));

        passesWithPressure(40.0, 0, 10);

        verify(publisher, never()).publishAlert(anyString());
        assertThat(sut.current().loaded()).isFalse();
    }

    @Test
    void should_judge_nothing_while_no_valve_is_registered() {
        when(registry.current()).thenReturn(Optional.empty());

        at(30);
        sut.check().as(StepVerifier::create).verifyComplete();

        verify(publisher, never()).publishAlert(anyString());
    }

    //a row the database did not take is stored with the next pass
    @Test
    void should_store_a_row_again_after_a_failed_write() {
        doReturn(Mono.error(new IllegalStateException("database down")))
            .doAnswer(call -> Mono.just(call.<WaterAlertEntity>getArgument(0).withId(7L)))
            .when(repository).save(any());

        passesWithPressure(40.0, 0, 5);
        assertThat(sut.current().unsaved()).hasSize(1);

        passesWithPressure(40.0, 6, 6);
        assertThat(sut.current().unsaved()).isEmpty();
        assertThat(sut.current().open().get(Alarm.NO_MAINS).id()).isEqualTo(7L);
    }

    @Test
    void should_end_a_pass_that_never_completes_at_its_bound() {
        when(repository.findByClosedAtIsNull()).thenReturn(Flux.never());

        StepVerifier.withVirtualTime(sut::check)
            .expectSubscription()
            .expectNoEvent(AlarmMonitor.LIMIT.minusSeconds(1))
            .thenAwait(Duration.ofSeconds(1))
            .verifyComplete();
    }

    //a pass a minute from 10:00 + first to 10:00 + last, the valve reporting the pressure before each
    private void passesWithPressure(final double kilopascals, final int first, final int last) {
        for (int minute = first; minute <= last; minute++) {
            at(minute);
            tracker.report(201, NumberStatus.builder().value(kilopascals).build());
            sut.check().as(StepVerifier::create).verifyComplete();
        }
    }

    //a pass a minute, the valve reporting its flow rate (m3/min) before each
    private void passesWithFlow(final double cubicMetres, final int first, final int last) {
        for (int minute = first; minute <= last; minute++) {
            at(minute);
            tracker.report(200, NumberStatus.builder().value(cubicMetres).build());
            sut.check().as(StepVerifier::create).verifyComplete();
        }
    }

    //a pass at 10:00 + minute, the valve reporting its state before it
    private void passWithValve(final boolean open, final int minute) {
        at(minute);
        tracker.report(200, BooleanStatus.builder().value(open).build());
        sut.check().as(StepVerifier::create).verifyComplete();
    }

    private void at(final int minute) {
        now.set(START.plus(Duration.ofMinutes(minute)));
    }
}
