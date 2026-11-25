package com.ishita.tripcoordinatorplatform.intelligence.explore;

import com.ishita.tripcoordinatorplatform.intelligence.google.GoogleRequestBudget;
import com.ishita.tripcoordinatorplatform.intelligence.location.LocationObservation;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import java.time.Instant;
import java.util.function.Consumer;

/** Explicit planning only: identity is not a geographic observation until Details succeeds. */
final class OriginLocationResolver {
    private OriginLocationResolver() {}

    static ExploreRequest resolve(ExploreRequest request, PlacesProvider places, GoogleRequestBudget budget) {
        return resolve(request, places, budget, place -> { });
    }

    static ExploreRequest resolve(ExploreRequest request, PlacesProvider places, GoogleRequestBudget budget,
            Consumer<PlaceDestination> placeSink) {
        if (request.originPlaceId() == null)
            return request;
        var place = budget.timed("originResolution", () -> places.destination(request.originPlaceId()));
        if (!PlaceDestination.isVerified(place, request.originPlaceId()))
            throw new ProviderUnavailableException("The saved starting place could not be geographically verified. No route was assumed.");
        placeSink.accept(place);
        return request
                .withResolvedOrigin(new LocationObservation(place.coordinates(), LocationObservation.Source.SELECTED, Instant.now(), null));
    }
}
