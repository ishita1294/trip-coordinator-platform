package com.ishita.tripcoordinatorplatform.response;

import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreAttribution;
import java.time.LocalDateTime;
import java.util.List;

public record GroupExplorePlace(String placeId, String name, String address, String mapsUri, Long travelMinutes, LocalDateTime startsAt,
        LocalDateTime endsAt, Long destinationId, List<String> dietChecks, List<String> warnings,
        List<ExploreAttribution> attributions) {}
