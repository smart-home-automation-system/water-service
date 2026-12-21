-- The pressure of the water valve by the minute (HAS-618): one row per minute of the house in which number:201 was
-- reported, in kPa (the unit of the device) - the minimum, the maximum and the average of the reports of that minute and
-- how many there were. A minute without a report has no row: missing is never 0. measured_at is the start of the minute,
-- house time without a zone (the hour repeated in October may hold two rows of one minute). Rows older than 730 days
-- are deleted every night.
CREATE TABLE water_pressure_reading
(
    id          BIGSERIAL PRIMARY KEY,
    measured_at TIMESTAMP        NOT NULL,
    min_kpa     DOUBLE PRECISION NOT NULL,
    max_kpa     DOUBLE PRECISION NOT NULL,
    avg_kpa     DOUBLE PRECISION NOT NULL,
    samples     INTEGER          NOT NULL CHECK (samples > 0)
);

CREATE INDEX water_pressure_reading_measured_at ON water_pressure_reading (measured_at);
