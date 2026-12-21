package cloud.cholewa.water.database.model;

import java.time.LocalDateTime;

//One bucket of the pressure history (HAS-618), in kPa as stored: the lowest and the highest report of its minutes and
//the average of every report, each minute weighted by its samples
public record PressureBucket(LocalDateTime at, double minKpa, double maxKpa, double avgKpa) {
}
