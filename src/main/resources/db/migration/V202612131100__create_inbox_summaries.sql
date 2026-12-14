CREATE TABLE inbox_summaries (
    user_id        bigint PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    last_opened_at timestamp(6) with time zone NOT NULL,
    summary        text,
    -- When the newest update in the summary was shown; anything later means the summary is out of date.
    covers_up_to   timestamp(6) with time zone
);
