package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePlanService.Added;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("!document-worker")
class PlanReceipts {
    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;

    PlanReceipts(JdbcTemplate jdbc, JsonMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    void save(Long trip, Long actor, UUID requestId, String digest, List<Long> itemIds) {
        jdbc.update(
                "INSERT INTO explore_plan_applications(trip_id,actor_id,request_id,request_sha256,itinerary_item_ids) "
                        + "VALUES (?,?,?,?,?)",
                trip, actor, requestId, digest, mapper.writeValueAsString(itemIds));
    }

    /** A submission key belongs to one actor, trip and exact plan. */
    Added find(Long trip, Long actor, UUID id, String digest) {
        return jdbc.query(
                "SELECT request_sha256,itinerary_item_ids FROM explore_plan_applications "
                        + "WHERE trip_id=? AND actor_id=? AND request_id=?",
                rs -> {
                    if (!rs.next())
                        return null;
                    if (!digest.equals(rs.getString(1)))
                        throw ExplorePlanService.stale("This submission ID already belongs to a different plan.");
                    var ids = new ArrayList<Long>();
                    mapper.readTree(rs.getString(2)).forEach(n -> ids.add(n.asLong()));
                    return new Added(id, List.copyOf(ids));
                }, trip, actor, id);
    }
}
