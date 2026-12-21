package cloud.cholewa.water.service;

import cloud.cholewa.water.database.model.PressureBucket;
import cloud.cholewa.water.database.repository.WaterPressureRepository;
import cloud.cholewa.water.infrastructure.error.ValveException;
import cloud.cholewa.water.model.PressureHistoryReply;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

//The history of the pressure (HAS-618): the rules of SoftenerRange, the kPa of the table as bar
class PressureHistoryServiceTest {

    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 20, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 21, 0, 0);

    private final WaterPressureRepository repository = mock(WaterPressureRepository.class);
    private final PressureHistoryService sut = new PressureHistoryService(repository, new OneAtATime());

    //a day in buckets of 5 min; bar by a decimal shift, rounded half up to 2 decimals
    @Test
    void should_answer_the_buckets_in_bar() {
        when(repository.history(FROM, TO, 300)).thenReturn(Flux.just(
            new PressureBucket(FROM, 310.0, 497.0, 434.004),
            new PressureBucket(FROM.plusMinutes(10), 495.04377, 495.04377, 495.045)));

        sut.history("2026-12-20T00:00", "2026-12-21T00:00").as(StepVerifier::create)
            .expectNext(new PressureHistoryReply(FROM, TO, 300, List.of(
                new PressureHistoryReply.Point(FROM, new BigDecimal("3.10"), new BigDecimal("4.97"),
                    new BigDecimal("4.34")),
                new PressureHistoryReply.Point(FROM.plusMinutes(10), new BigDecimal("4.95"), new BigDecimal("4.95"),
                    new BigDecimal("4.95")))))
            .verifyComplete();
    }

    //the bucket is the service's: 30 min up to 8 days, a day beyond 31
    @Test
    void should_choose_the_bucket_by_the_length_of_the_range() {
        when(repository.history(any(), any(), anyLong())).thenReturn(Flux.empty());

        sut.history("2026-12-14T00:00", "2026-12-21T00:00").as(StepVerifier::create)
            .assertNext(reply -> assertThat(reply.bucketSeconds()).isEqualTo(1800))
            .verifyComplete();
        sut.history("2026-01-01T00:00", "2026-12-21T00:00").as(StepVerifier::create)
            .assertNext(reply -> assertThat(reply.points()).isEmpty())
            .verifyComplete();

        verify(repository).history(LocalDateTime.of(2026, 1, 1, 0, 0), TO, 86_400);
    }

    //every refusal is INVALID_RANGE with its reason, and nothing is read
    @Test
    void should_refuse_a_range_that_breaks_a_rule() {
        sut.history(null, "2026-12-21T00:00").as(StepVerifier::create)
            .verifyErrorSatisfies(failure -> assertThat(failure).isInstanceOf(ValveException.class)
                .hasMessageContaining("from is required"));
        sut.history("2026-12-21T00:00", "2026-12-20T00:00").as(StepVerifier::create)
            .verifyErrorSatisfies(failure -> assertThat(failure).hasMessageContaining("from must be before to"));
        sut.history("2025-12-19T00:00", "2026-12-21T00:00").as(StepVerifier::create)
            .verifyErrorSatisfies(failure -> assertThat(failure).hasMessageContaining("366 days"));
        sut.history("yesterday", "2026-12-21T00:00").as(StepVerifier::create)
            .verifyErrorSatisfies(failure -> assertThat(failure).hasMessageContaining("'yesterday'"));

        verifyNoInteractions(repository);
    }

    //a read that hangs is cut off, so it never holds a connection of the pool of 2 for good
    @Test
    void should_cut_off_a_read_that_hangs() {
        when(repository.history(any(), any(), anyLong())).thenReturn(Flux.never());

        StepVerifier.withVirtualTime(() -> sut.history("2026-12-20T00:00", "2026-12-21T00:00"))
            .expectSubscription()
            .thenAwait(PressureHistoryService.QUERY_TIMEOUT.plus(Duration.ofSeconds(1)))
            .verifyError(TimeoutException.class);
    }
}
