-- The free-time window a place search answered with, so "Plan this" still works when the chat is reopened.
-- It is our own window ID, not Google content.
ALTER TABLE ai_messages ADD COLUMN places_window_id varchar(200);
