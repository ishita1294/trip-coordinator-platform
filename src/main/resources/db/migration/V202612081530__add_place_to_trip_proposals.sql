ALTER TABLE trip_proposals ADD COLUMN google_place_id varchar(255);
ALTER TABLE trip_proposals ADD COLUMN destination_id bigint REFERENCES destinations (id) ON DELETE CASCADE;
