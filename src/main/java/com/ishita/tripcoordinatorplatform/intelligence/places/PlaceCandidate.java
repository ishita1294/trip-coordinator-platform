package com.ishita.tripcoordinatorplatform.intelligence.places;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreIntent;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePreference;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

// Ephemeral facts; duration is null unless verified. editorialSummary and servesVegetarianFood are never stored.
public record PlaceCandidate(String id, String name, String address, Coordinates coordinates,
        String mapsUri, List<String> types, OpeningHours hours, Duration verifiedDuration,
        String durationSource, boolean admissionRequiresVerification, List<Attribution> attributions, String primaryType, Double rating,
                Integer reviewCount, Set<ExplorePreference> interests,
        Set<ExploreIntent> intents, String timeZone,
        String editorialSummary, Boolean servesVegetarianFood, boolean searchedForSights, String priceLevel, String areaName) {
    /** A landmark found by a search for sights is a wanted sight, not a generic landmark. */
    public PlaceCandidate withSearchedForSights() {
        return new PlaceCandidate(id, name, address, coordinates, mapsUri, types, hours, verifiedDuration, durationSource,
            admissionRequiresVerification, attributions, primaryType, rating, reviewCount, interests, intents, timeZone, editorialSummary,
            servesVegetarianFood, true, priceLevel, areaName);
    }
    public record Attribution(String name, String uri) {}
    public record OpeningInterval(Instant opensAt, Instant closesAt) {}
    public enum HoursKind { CURRENT, USUAL }

    /** Times up to currentUntil are Google's date-specific hours (holidays included); after that, the usual weekly pattern. */
    public record OpeningHours(Instant coverageStart, Instant coverageEnd, List<OpeningInterval> intervals, Instant currentUntil) {

        public HoursKind kindFor(Instant visitEnd) {
            return currentUntil != null && visitEnd.isAfter(currentUntil) ? HoursKind.USUAL : HoursKind.CURRENT;
        }
    }
}
