package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.AssistantExplore;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreWindow;
import com.ishita.tripcoordinatorplatform.intelligence.planning.FreeTimeOpportunities;
import com.ishita.tripcoordinatorplatform.repository.AIMessagePlaceRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Service;

/** The free-time windows a place was shown for earlier in a conversation, as they stand on the trip's schedule now. */
@Service
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ShownPlaceWindows {
    private final AIMessagePlaceRepository shownPlaces;
    private final FreeTimeOpportunities opportunities;
    private final Clock clock;

    public ShownPlaceWindows(AIMessagePlaceRepository shownPlaces, FreeTimeOpportunities opportunities, ObjectProvider<Clock> clocks) {
        this.shownPlaces = shownPlaces;
        this.opportunities = opportunities;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
    }

    /** A window the schedule no longer has is left out, so a place shown for it can't be added any more. */
    public List<ExploreWindow> windowsFor(Long tripId, Long actorId, UUID conversationId, String placeId) {
        var windowIds = shownPlaces.windowIdsShown(conversationId, placeId);
        if (windowIds.isEmpty())
            return List.of();
        Instant now = clock.instant();
        return opportunities.read(tripId, actorId, Map.of(), now).opportunities().stream()
                .filter(window -> windowIds.contains(window.id())).map(AssistantExplore::window).toList();
    }
}
