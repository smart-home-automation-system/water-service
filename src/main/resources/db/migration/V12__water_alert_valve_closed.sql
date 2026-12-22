-- The water valve found closed (HAS-619) is an episode of water_alert too: opened at the first report of the closed valve,
-- closed at the first report of the open one. Only the kinds a row may have change; 0.20.0 reads a row of the new kind as
-- one it does not know (a WARN, the row left alone)
ALTER TABLE water_alert DROP CONSTRAINT water_alert_kind_check;

ALTER TABLE water_alert
    ADD CONSTRAINT water_alert_kind_check
        CHECK (kind IN ('no mains', 'offline', 'frost', 'high flow', 'continuous flow', 'empty house flow',
                        'low salt', 'softener leak', 'excessive use', 'softener valve', 'softener resin',
                        'softener error', 'softener offline', 'valve closed'));
