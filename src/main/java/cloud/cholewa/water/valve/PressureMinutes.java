package cloud.cholewa.water.valve;

import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

//The pressure of the valve gathered by the minute of the house for its history (HAS-618): every report of number:201 -
//MQTT on a change, the read of every minute - goes into the minute of its time, kept as the minimum, the maximum and the
//average of its reports (a short fall while water is taken would be lost in an average alone). ValveSnapshot takes the
//ended minutes out every minute and stores them; a minute without a report has nothing to take - missing is never 0. The
//last will of the valve and another valve in the registry forget what was gathered. In memory - the pod is Recreate,
//never scaled - so a restart loses the running minute. Called on the thread of the report and by the snapshot, so every
//method is synchronized; none blocks for longer than a map operation
@Component
public class PressureMinutes implements ValveListener {

    private final Map<LocalDateTime, Gathered> minutes = new TreeMap<>();

    @Override
    public synchronized void pressure(final double kilopascals, final LocalDateTime at) {
        minutes.computeIfAbsent(minuteOf(at), minute -> new Gathered()).add(kilopascals);
    }

    @Override
    public synchronized void forget() {
        minutes.clear();
    }

    //Every minute but the one running at "now", oldest first, taken out. Not "before now": the house time goes back an
    //hour in October, and a minute of the hour before the change would otherwise stay until the clock passed it again,
    //gathering the reports of the repeated hour as well
    public synchronized List<PressureMinute> takeEnded(final LocalDateTime now) {
        final LocalDateTime running = minuteOf(now);
        final List<PressureMinute> ended = new ArrayList<>();
        minutes.entrySet().removeIf(entry -> {
            if (entry.getKey().equals(running)) {
                return false;
            }
            ended.add(entry.getValue().of(entry.getKey()));
            return true;
        });
        return ended;
    }

    private static LocalDateTime minuteOf(final LocalDateTime at) {
        return at.truncatedTo(ChronoUnit.MINUTES);
    }

    //One ended minute of the pressure, in kPa: at least one report, so every value is there
    public record PressureMinute(LocalDateTime minute, double min, double max, double avg, int samples) {
    }

    private static final class Gathered {

        private double min = Double.POSITIVE_INFINITY;
        private double max = Double.NEGATIVE_INFINITY;
        private double sum;
        private int samples;

        void add(final double kilopascals) {
            min = Math.min(min, kilopascals);
            max = Math.max(max, kilopascals);
            sum += kilopascals;
            samples++;
        }

        PressureMinute of(final LocalDateTime minute) {
            return new PressureMinute(minute, min, max, sum / samples, samples);
        }
    }
}
