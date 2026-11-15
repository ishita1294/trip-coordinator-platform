-- Optional free-text answer to "What should I keep in mind for this trip?" (at most 2,000 characters; no notes = NULL).
ALTER TABLE trip ADD COLUMN trip_notes varchar(2000);
