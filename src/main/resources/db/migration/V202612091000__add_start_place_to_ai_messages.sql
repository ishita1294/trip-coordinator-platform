-- The place a startFrom search started from, kept so a reopened card plans from the same start. Only the ID, never a name.
ALTER TABLE ai_messages ADD COLUMN places_start_place_id varchar(255);
