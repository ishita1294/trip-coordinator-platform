ALTER TABLE users ADD COLUMN setup_done_at timestamp with time zone;
-- Marked done so only new sign-ups see the setup quiz.
UPDATE users SET setup_done_at = now();
