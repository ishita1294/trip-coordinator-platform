-- The time zone a hand-added itinerary item happens in, as an IANA name such as Asia/Kolkata.
-- Optional, and not filled in for items that already exist: we never guess a zone.
ALTER TABLE itinerary_items ADD COLUMN time_zone varchar(100);
