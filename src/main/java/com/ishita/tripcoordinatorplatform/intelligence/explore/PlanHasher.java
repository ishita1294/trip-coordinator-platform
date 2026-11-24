package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.util.Hashes;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("!document-worker")
class PlanHasher {
    private final JsonMapper mapper;

    PlanHasher(JsonMapper mapper) {
        this.mapper = mapper;
    }

    /** Independent of map order, so a retry on another server recognizes the same plan. */
    String hash(Object value) {
        String json = mapper.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsString(value);
        return Hashes.sha256Hex(json);
    }
}
