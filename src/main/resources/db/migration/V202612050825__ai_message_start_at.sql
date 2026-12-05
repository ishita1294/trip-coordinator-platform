-- The start time (24-hour HH:mm, local to the window) a place search used, so "Plan these" and a reopened "Plan this"
-- start from it. It is our own planning value, not Google content.
ALTER TABLE ai_messages ADD COLUMN places_start_at varchar(5);
ALTER TABLE ai_messages ADD CONSTRAINT ai_messages_places_start_at_check
    CHECK (places_start_at IS NULL OR places_start_at ~ '^([01][0-9]|2[0-3]):[0-5][0-9]$');
