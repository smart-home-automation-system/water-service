package cloud.cholewa.water.alarm;

import cloud.cholewa.water.command.ValveCommand;
import cloud.cholewa.water.command.ValveCommands;
import cloud.cholewa.water.database.repository.WaterValveCommandRepository;
import cloud.cholewa.water.valve.ValveListener;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

//Since when the water valve is open or closed (HAS-619), told of every report of boolean:200 as it arrives - MQTT on
//a change, the RPC read of every minute. The time of a report moves with every read, so the episode of a closed valve
//opens at the first report of the closed state, kept here; found - no other state was reported before it since the start
//of the pod or since the valve was forgotten (its last will, another valve), so the closing itself was not seen.
//Why it closed: a close command sent within its window before the closing names its source - the one this pod sent first
//(held from its sending, before the valve answered and its row was stored), else water_valve_command
@Slf4j
@Component
@RequiredArgsConstructor
public class ValvePosition implements ValveListener {

    static final Duration CAUSE_TIMEOUT = Duration.ofSeconds(10);

    private final WaterValveCommandRepository repository;
    private final ValveCommands valveCommands;
    private final AtomicReference<Position> latest = new AtomicReference<>();

    //open - the state reported; since - its first report; found - no other state seen before it
    record Position(boolean open, LocalDateTime since, boolean found) {
    }

    //source - of the close command that closed the valve, null when none did; read - false when water_valve_command
    //could not be read, so the cause is not known
    record Cause(String source, boolean read) {

        static final Cause NOT_COMMANDED = new Cause(null, true);
        static final Cause NOT_READ = new Cause(null, false);
    }

    Optional<Position> current() {
        return Optional.ofNullable(latest.get());
    }

    @Override
    public void state(final boolean open, final LocalDateTime at) {
        latest.updateAndGet(held -> next(held, open, at));
    }

    private static Position next(final Position held, final boolean open, final LocalDateTime at) {
        if (held == null) {
            return new Position(open, at, true);
        }
        return held.open() == open ? held : new Position(open, at, false);
    }

    @Override
    public void forget() {
        latest.set(null);
    }

    //the close command sent within its window up to closedAt; a failed read is a cause not known, never "not commanded"
    Mono<Cause> cause(final LocalDateTime closedAt) {
        return Mono.justOrEmpty(valveCommands.lastSent())
            .filter(command -> !command.open() && within(command.at(), closedAt))
            .map(command -> new Cause(command.source(), true))
            .switchIfEmpty(Mono.defer(() -> stored(closedAt)));
    }

    private static boolean within(final LocalDateTime commandedAt, final LocalDateTime closedAt) {
        return !commandedAt.isAfter(closedAt) && !commandedAt.isBefore(closedAt.minus(ValveCommand.WINDOW));
    }

    private Mono<Cause> stored(final LocalDateTime closedAt) {
        return repository.findCloseSource(closedAt.minus(ValveCommand.WINDOW), closedAt)
            .timeout(CAUSE_TIMEOUT)
            .map(source -> new Cause(source, true))
            .defaultIfEmpty(Cause.NOT_COMMANDED)
            .onErrorResume(failure -> Mono.fromSupplier(() -> {
                log.warn("The commands of the water valve could not be read for why it closed: {}", failure.toString());
                return Cause.NOT_READ;
            }));
    }
}
