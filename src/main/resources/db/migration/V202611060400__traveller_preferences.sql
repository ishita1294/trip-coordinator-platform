-- What a traveller likes, saved once per person (their own default).
CREATE TABLE traveller_preferences (
    user_id bigint NOT NULL PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    preferences jsonb NOT NULL,
    updated_at timestamp with time zone NOT NULL,
    CONSTRAINT traveller_preferences_preferences_check CHECK ((jsonb_typeof(preferences) = 'object'::text))
);

-- What a traveller wants differently on one trip. Only the fields they changed are filled in.
-- It belongs to the person's membership of that trip, so it is removed with the person, the trip, or their membership.
CREATE TABLE trip_member_preferences (
    id bigserial PRIMARY KEY,
    trip_id bigint NOT NULL,
    user_id bigint NOT NULL,
    preferences jsonb NOT NULL,
    updated_at timestamp with time zone NOT NULL,
    CONSTRAINT trip_member_preferences_unique UNIQUE (trip_id, user_id),
    CONSTRAINT trip_member_preferences_member_fkey FOREIGN KEY (trip_id, user_id)
        REFERENCES trip_members (trip_id, user_id) ON DELETE CASCADE,
    CONSTRAINT trip_member_preferences_preferences_check CHECK ((jsonb_typeof(preferences) = 'object'::text))
);
