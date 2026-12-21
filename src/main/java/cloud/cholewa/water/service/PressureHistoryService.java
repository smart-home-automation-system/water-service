package cloud.cholewa.water.service;

import cloud.cholewa.water.database.model.PressureBucket;
import cloud.cholewa.water.database.repository.WaterPressureRepository;
import cloud.cholewa.water.model.PressureHistoryReply;
import cloud.cholewa.water.softener.SoftenerRange;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

//The history of the pressure of the water valve (HAS-618), read from water_pressure_reading. The rules of the range are
//those of the softener history (SoftenerRange: at most 366 days, the bucket chosen by the length, the parameters read as
//text, every refusal INVALID_RANGE with its reason). One statement through the index on measured_at, the whole of it cut
//off after QUERY_TIMEOUT (R2DBC has no statement timeout, and a hung read would hold one of the two connections of the
//pool), the reads one at a time with those of the softener (the OneAtATime they share). The kPa of the table become
//bar - the unit of the house, by a decimal shift of BigDecimal as in GET /valve, never a division of doubles
@Service
@RequiredArgsConstructor
public class PressureHistoryService {

    static final Duration QUERY_TIMEOUT = Duration.ofSeconds(10);
    private static final int KPA_PER_BAR = 2;
    private static final int BAR_SCALE = 2;

    private final WaterPressureRepository waterPressureRepository;
    private final OneAtATime oneAtATime;

    public Mono<PressureHistoryReply> history(final String fromText, final String toText) {
        return Mono.fromSupplier(() -> rangeOf(fromText, toText))
            .flatMap(this::read);
    }

    private static Query rangeOf(final String fromText, final String toText) {
        final LocalDateTime from = SoftenerRange.dateTime("from", fromText);
        final LocalDateTime to = SoftenerRange.dateTime("to", toText);
        SoftenerRange.check(from, to);
        return new Query(from, to, SoftenerRange.bucket(from, to).toSeconds());
    }

    private Mono<PressureHistoryReply> read(final Query query) {
        return oneAtATime.run(waterPressureRepository.history(query.from(), query.to(), query.bucketSeconds())
                .map(PressureHistoryService::pointOf)
                .collectList()
                .timeout(QUERY_TIMEOUT))
            .map(points -> replyOf(query, points));
    }

    private static PressureHistoryReply replyOf(final Query query, final List<PressureHistoryReply.Point> points) {
        return new PressureHistoryReply(query.from(), query.to(), query.bucketSeconds(), points);
    }

    static PressureHistoryReply.Point pointOf(final PressureBucket bucket) {
        return new PressureHistoryReply.Point(bucket.at(), bar(bucket.minKpa()), bar(bucket.maxKpa()),
            bar(bucket.avgKpa()));
    }

    private static BigDecimal bar(final double kilopascals) {
        return BigDecimal.valueOf(kilopascals).movePointLeft(KPA_PER_BAR).setScale(BAR_SCALE, RoundingMode.HALF_UP);
    }

    private record Query(LocalDateTime from, LocalDateTime to, long bucketSeconds) {
    }
}
