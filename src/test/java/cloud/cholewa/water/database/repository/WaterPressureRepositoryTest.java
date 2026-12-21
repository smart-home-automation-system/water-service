package cloud.cholewa.water.database.repository;

import cloud.cholewa.water.database.model.PressureBucket;
import cloud.cholewa.water.valve.PressureMinutes.PressureMinute;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.r2dbc.test.autoconfigure.DataR2dbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import reactor.test.StepVerifier;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Map;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;

//The SQL of the pressure history (HAS-618, V11) is PostgreSQL's own, so it runs against a PostgreSQL in Docker, on the
//tables the migrations of the service create - the setup of WaterMeterRepositoryTest. Without a Docker the test fails
@DataR2dbcTest
@Testcontainers
@ActiveProfiles("test")
@Import(WaterPressureRepository.class)
class WaterPressureRepositoryTest {

    private static final LocalDateTime DAY = LocalDateTime.of(2026, 12, 20, 0, 0);
    private static final TimeZone ZONE_OF_THE_BUILD = TimeZone.getDefault();

    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @Autowired
    private WaterPressureRepository sut;

    @Autowired
    private DatabaseClient databaseClient;

    @DynamicPropertySource
    static void connectToTheContainer(final DynamicPropertyRegistry registry) {
        registry.add("spring.r2dbc.url", () -> "r2dbc:postgresql://%s:%d/%s".formatted(
            POSTGRES.getHost(), POSTGRES.getMappedPort(5432), POSTGRES.getDatabaseName()));
        registry.add("spring.r2dbc.username", POSTGRES::getUsername);
        registry.add("spring.r2dbc.password", POSTGRES::getPassword);
    }

    @BeforeAll
    static void liveOnTheClockOfTheHouseAndMigrate() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Warsaw"));

        Flyway.configure()
            .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
            .load()
            .migrate();
    }

    @AfterAll
    static void giveTheZoneBack() {
        TimeZone.setDefault(ZONE_OF_THE_BUILD);
    }

    @BeforeEach
    void forgetThePressure() {
        databaseClient.sql("DELETE FROM water_pressure_reading").then().as(StepVerifier::create).verifyComplete();
    }

    //a row a minute, in the kPa of the device and its time of the house
    @Test
    void should_store_a_minute() {
        storeMinute(DAY.plusHours(10), 310.0, 497.0, 434.0, 3);

        databaseClient.sql("SELECT measured_at, min_kpa, max_kpa, avg_kpa, samples FROM water_pressure_reading")
            .fetch().all()
            .as(StepVerifier::create)
            .expectNext(Map.of("measured_at", DAY.plusHours(10), "min_kpa", 310.0, "max_kpa", 497.0, "avg_kpa", 434.0,
                "samples", 3))
            .verifyComplete();
    }

    //a bucket keeps the lowest and the highest report of its minutes, its average weighs each minute by its samples; a
    //bucket without a minute has no point - missing is never 0
    @Test
    void should_answer_the_buckets_that_have_a_minute() {
        storeMinute(DAY.plusMinutes(1), 480.0, 500.0, 490.0, 3);
        storeMinute(DAY.plusMinutes(4), 300.0, 495.0, 450.0, 1);
        storeMinute(DAY.plusMinutes(12), 495.0, 495.0, 495.0, 2);

        sut.history(DAY, DAY.plusDays(1), 300).as(StepVerifier::create)
            .assertNext(bucket -> {
                assertThat(bucket.at()).isEqualTo(DAY);
                assertThat(bucket.minKpa()).isEqualTo(300.0);
                assertThat(bucket.maxKpa()).isEqualTo(500.0);
                assertThat(bucket.avgKpa()).isEqualTo(480.0);
            })
            .expectNext(new PressureBucket(DAY.plusMinutes(10), 495.0, 495.0, 495.0))
            .verifyComplete();
    }

    //the range includes its start and not its end; a bucket of a day starts at midnight of the house
    @Test
    void should_answer_the_range_from_its_start_up_to_its_end() {
        storeMinute(DAY.minusMinutes(1), 400.0, 400.0, 400.0, 1);
        storeMinute(DAY, 450.0, 450.0, 450.0, 1);
        storeMinute(DAY.plusHours(23).plusMinutes(59), 470.0, 470.0, 470.0, 1);
        storeMinute(DAY.plusDays(1), 490.0, 490.0, 490.0, 1);

        sut.history(DAY, DAY.plusDays(1), 86_400).as(StepVerifier::create)
            .expectNext(new PressureBucket(DAY, 450.0, 470.0, 460.0))
            .verifyComplete();
    }

    //the nightly retention: every minute before the bound, the latest included - none is "the valve as it is now"
    @Test
    void should_delete_the_minutes_before_a_time() {
        storeMinute(DAY.minusDays(1), 400.0, 400.0, 400.0, 1);
        storeMinute(DAY.minusMinutes(1), 400.0, 400.0, 400.0, 1);
        storeMinute(DAY, 450.0, 450.0, 450.0, 1);

        sut.deleteBefore(DAY).as(StepVerifier::create).expectNext(2L).verifyComplete();

        sut.history(DAY.minusDays(2), DAY.plusDays(1), 86_400).as(StepVerifier::create)
            .expectNext(new PressureBucket(DAY, 450.0, 450.0, 450.0))
            .verifyComplete();
    }

    //the history and the retention go through the index on measured_at
    @Test
    void should_index_the_time_of_a_minute() {
        databaseClient.sql("SELECT indexdef FROM pg_indexes WHERE tablename = 'water_pressure_reading'")
            .map(row -> row.get("indexdef", String.class))
            .all()
            .as(StepVerifier::create)
            .recordWith(ArrayList::new)
            .thenConsumeWhile(definition -> true)
            .consumeRecordedWith(definitions -> assertThat(definitions)
                .anyMatch(definition -> definition.contains("(measured_at)")))
            .verifyComplete();
    }

    private void storeMinute(final LocalDateTime minute, final double min, final double max, final double avg,
                        final int samples) {
        sut.recordMinute(new PressureMinute(minute, min, max, avg, samples)).as(StepVerifier::create).verifyComplete();
    }
}
