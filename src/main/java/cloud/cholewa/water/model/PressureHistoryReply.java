package cloud.cholewa.water.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * {@code GET /home/water/pressure/history} (HAS-618): the pressure of the water valve over a range, in buckets of one
 * width - the shape of the softener history without its metric.<br>
 * {@code from}, {@code to} - the range as it was asked for; it includes its start and not its end.<br>
 * {@code bucketSeconds} - the width of a bucket, chosen from the length of the range (5 min up to 2 days, 30 min up to 8,
 * 2 h up to 31, a day up to 366).<br>
 * {@code points} - one per bucket with a stored minute, oldest first; a bucket in which the valve was not heard has no
 * point. Every date-time is wall-clock time of the house.
 */
public record PressureHistoryReply(
    LocalDateTime from,
    LocalDateTime to,
    long bucketSeconds,
    List<Point> points
) {

    /**
     * {@code at} - the start of the bucket, aligned to the clock of the house.<br>
     * {@code min}, {@code max} - the lowest and the highest report of the bucket, {@code avg} - the average of every
     * report in it; bar, rounded to 2 decimals (the device reports kPa).
     */
    public record Point(LocalDateTime at, BigDecimal min, BigDecimal max, BigDecimal avg) {
    }
}
