-- Remembers which Google place an activity came from (the place ID only, never Google's content), so a place already
-- on the itinerary is not recommended again.
ALTER TABLE activities ADD COLUMN google_place_id varchar(255);
CREATE INDEX activities_trip_google_place ON activities (trip_id, google_place_id);
