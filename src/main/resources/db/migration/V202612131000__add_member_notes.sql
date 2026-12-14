-- Notes people write on a shared plan or a poll, where they can @mention each other.
ALTER TABLE itinerary_items ADD COLUMN member_note varchar(500);
ALTER TABLE trip_polls ADD COLUMN note varchar(500);
