-- Remembers the meeting place a traveller confirmed for a booking: the Google place ID only (never Google's name, address or
-- coordinates), plus when it was confirmed. Values that came from the booking document are not touched.
ALTER TABLE reservations ADD COLUMN meeting_place_id varchar(255);
ALTER TABLE reservations ADD COLUMN meeting_place_confirmed_at timestamp with time zone;
ALTER TABLE reservations ADD CONSTRAINT reservations_meeting_place_id_shape
    CHECK (meeting_place_id IS NULL OR (meeting_place_id ~ '^[A-Za-z0-9_-]{1,255}$' AND meeting_place_confirmed_at IS NOT NULL));
