-- A change is applied to the trip it was checked against, which a chat with no trip cannot supply.
-- Existing rows were local test data only.
DELETE FROM ai_message_changes;
ALTER TABLE ai_message_changes ADD COLUMN trip_id bigint NOT NULL REFERENCES trip (id) ON DELETE CASCADE;
