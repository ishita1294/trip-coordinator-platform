-- How long the answer planned to spend at each suggested place, so a reopened "Plan this" fits the same free time.
-- It is our own planning number, not Google content.
ALTER TABLE ai_message_places ADD COLUMN visit_minutes integer;
ALTER TABLE ai_message_places ADD CONSTRAINT ai_message_places_visit_minutes_check
    CHECK (visit_minutes IS NULL OR visit_minutes BETWEEN 1 AND 1440);
