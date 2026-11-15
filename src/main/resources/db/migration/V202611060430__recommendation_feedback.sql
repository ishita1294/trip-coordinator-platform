-- What a traveller did with a recommended place: added it, or dismissed it (optionally saying why).
-- The only Google detail kept is the place ID. The interest is our own category, not Google's.
CREATE TABLE recommendation_feedback (
    id bigserial PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    trip_id bigint NOT NULL REFERENCES trip (id) ON DELETE CASCADE,
    place_id varchar(255) NOT NULL,
    interest varchar(20),
    action varchar(10) NOT NULL,
    reason varchar(20),
    created_at timestamp with time zone NOT NULL,
    CONSTRAINT recommendation_feedback_action_check CHECK (action IN ('ADDED', 'DISMISSED')),
    CONSTRAINT recommendation_feedback_reason_check
        CHECK (reason IS NULL OR (action = 'DISMISSED'
               AND reason IN ('NOT_INTERESTED', 'TOO_FAR', 'TOO_EXPENSIVE', 'ALREADY_BEEN'))),
    CONSTRAINT recommendation_feedback_one_per_action UNIQUE (user_id, trip_id, place_id, action)
);
