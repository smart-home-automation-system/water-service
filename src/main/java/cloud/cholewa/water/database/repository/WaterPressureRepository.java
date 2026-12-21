package cloud.cholewa.water.database.repository;

import cloud.cholewa.water.database.model.PressureBucket;
import cloud.cholewa.water.valve.PressureMinutes.PressureMinute;
import lombok.RequiredArgsConstructor;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;

//The pressure of the water valve by the minute (HAS-618, V11). PostgreSQL only - WaterPressureRepositoryTest runs it
//against a PostgreSQL in Docker. A statement each, so a write or a read holds a connection of the pool of 2 for one round
//trip at a time
@Repository
@RequiredArgsConstructor
public class WaterPressureRepository {

    private static final String RECORD = """
        INSERT INTO water_pressure_reading (measured_at, min_kpa, max_kpa, avg_kpa, samples)
        VALUES (:at, :min, :max, :avg, :samples)
        """;

    //The minutes of [from, to) in buckets of "bucketSeconds", oldest first - the bucketing of the other histories:
    //measured_at is the wall-clock time of the house without a zone, and the epoch of such a value counts from its own
    //midnight, so a bucket that divides a day starts on the clock of the house. The average of a bucket weighs each minute
    //by its samples. A bucket without a minute has no row - the dashboard draws a gap
    private static final String HISTORY = """
        SELECT TIMESTAMP 'epoch'
                   + floor(extract(epoch FROM measured_at) / :bucketSeconds) * :bucketSeconds * INTERVAL '1 second' AS at,
               min(min_kpa) AS min_kpa,
               max(max_kpa) AS max_kpa,
               sum(avg_kpa * samples) / sum(samples) AS avg_kpa
        FROM water_pressure_reading
        WHERE measured_at >= :from
          AND measured_at < :to
        GROUP BY at
        ORDER BY at
        """;

    private static final String DELETE_BEFORE = """
        DELETE FROM water_pressure_reading WHERE measured_at < :before
        """;

    private final DatabaseClient databaseClient;

    public Mono<Void> recordMinute(final PressureMinute minute) {
        return databaseClient.sql(RECORD)
            .bind("at", minute.minute())
            .bind("min", minute.min())
            .bind("max", minute.max())
            .bind("avg", minute.avg())
            .bind("samples", minute.samples())
            .fetch()
            .rowsUpdated()
            .then();
    }

    //the buckets of [from, to) that have a minute, oldest first
    public Flux<PressureBucket> history(final LocalDateTime from, final LocalDateTime to, final long bucketSeconds) {
        return databaseClient.sql(HISTORY)
            .bind("bucketSeconds", bucketSeconds)
            .bind("from", from)
            .bind("to", to)
            .map(row -> new PressureBucket(row.get("at", LocalDateTime.class), row.get("min_kpa", Double.class),
                row.get("max_kpa", Double.class), row.get("avg_kpa", Double.class)))
            .all();
    }

    //the number of minutes deleted
    public Mono<Long> deleteBefore(final LocalDateTime before) {
        return databaseClient.sql(DELETE_BEFORE)
            .bind("before", before)
            .fetch()
            .rowsUpdated();
    }
}
