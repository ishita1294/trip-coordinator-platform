package com.ishita.tripcoordinatorplatform.intelligence.google;

import com.ishita.tripcoordinatorplatform.intelligence.explore.ExploreIntent;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ExplorePreference;
import com.ishita.tripcoordinatorplatform.intelligence.explore.ProviderUnavailableException;
import com.ishita.tripcoordinatorplatform.intelligence.location.Coordinates;
import com.ishita.tripcoordinatorplatform.intelligence.places.AreaTypes;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate.Attribution;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate.OpeningHours;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceCandidate.OpeningInterval;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceDestination;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceIds;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlaceTypeGroups;
import com.ishita.tripcoordinatorplatform.intelligence.places.PlacesProvider;
import com.ishita.tripcoordinatorplatform.intelligence.places.TextSearchTrace;
import com.ishita.tripcoordinatorplatform.intelligence.recommendation.InterestSearchMap;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class GooglePlacesProvider implements PlacesProvider {
    private static final String BASE_MASK = "places.id,places.displayName,places.formattedAddress,places.location,places.googleMapsUri,"
            + "places.types,places.primaryType,places.rating,places.userRatingCount,places.businessStatus,"
            + "places.currentOpeningHours,places.regularOpeningHours,places.priceLevel,"
        + "places.timeZone,places.attributions,places.addressComponents";
    /** Billed in Google's higher "Enterprise + Atmosphere" tier; app.explore.places.rich-facts=false returns to the cheaper tier. */
    private static final String RICH_FACTS_MASK = ",places.editorialSummary,places.servesVegetarianFood";
    private final GoogleMapsClient client;
    private final String candidateMask;

    public GooglePlacesProvider(GoogleMapsClient client) { this(client, true); }

    @Autowired
    public GooglePlacesProvider(GoogleMapsClient client,
            @Value("${app.explore.places.rich-facts:true}") boolean richFacts) {
        this.client = client;
        this.candidateMask = richFacts ? BASE_MASK + RICH_FACTS_MASK : BASE_MASK;
    }

    @Override
    public List<PlaceCandidate> nearby(Coordinates origin, ExplorePreference preference, int radiusMeters, int limit) {
        return nearby(origin, preference, null, radiusMeters, limit);
    }

    @Override
    public List<PlaceCandidate> nearbyOfTypes(Coordinates origin, ExplorePreference category, List<String> types, int radiusMeters,
            int limit) {
        return nearbySearch(origin, category, null, types, radiusMeters, limit);
    }

    @Override
    public List<PlaceCandidate> nearby(Coordinates origin, ExplorePreference preference, ExploreIntent intent, int radiusMeters,
            int limit) {
        return nearbySearch(origin, preference, intent, null, radiusMeters, limit);
    }

    private List<PlaceCandidate> nearbySearch(Coordinates origin, ExplorePreference preference, ExploreIntent intent,
            List<String> typesOverride, int radiusMeters, int limit) {
        Map<String, Object> request = new HashMap<>();
        request.put("maxResultCount", Math.min(limit, 20));
        request.put("rankPreference", "POPULARITY");
        request.put("locationRestriction", Map.of("circle", Map.of("center",
                Map.of("latitude", origin.latitude(), "longitude", origin.longitude()), "radius", radiusMeters)));
        List<String> types = switch (preference) {
            case CULTURE -> PlaceTypeGroups.MUSEUMS;
            case FOOD -> PlaceTypeGroups.FOOD;
            case SHOPPING -> PlaceTypeGroups.SHOPPING;
            case OUTDOORS, RELAXATION -> PlaceTypeGroups.PARK;
            case SIGHTSEEING -> PlaceTypeGroups.LANDMARKS;
            case ENTERTAINMENT -> PlaceTypeGroups.ENTERTAINMENT;
            case ANYTHING -> List.of("museum", "art_gallery", "cultural_center", "tourist_attraction", "historical_landmark",
                    "observation_deck", "plaza", "historical_place", "castle",
                    "cafe", "coffee_shop", "restaurant", "bakery", "food_court", "dessert_shop", "ice_cream_shop",
                    "park", "botanical_garden", "hiking_area", "shopping_mall", "department_store", "market", "farmers_market",
                            "flea_market", "book_store",
                    "movie_theater", "performing_arts_theater", "bowling_alley", "amusement_center", "amusement_park", "video_arcade",
                            "concert_hall");
        };
        if (intent != null) types = intentTypes(intent);
        if (typesOverride != null && !typesOverride.isEmpty()) types = typesOverride;
        String mask = candidateMask;
        JsonNode response;
        if (intent == ExploreIntent.BOOKS_STATIONERY) {
            // Google has no stationery-store Nearby type; text relevance plus business evidence is required.
            request.remove("maxResultCount"); request.remove("rankPreference"); request.remove("locationRestriction");
            request.put("textQuery", "bookstores and stationery stores"); request.put("pageSize", Math.min(limit, 20));
            request.put("locationBias", Map.of("circle", Map.of("center", Map.of("latitude", origin.latitude(), "longitude",
                    origin.longitude()), "radius", radiusMeters)));
            response = client.post("https://places.googleapis.com/v1/places:searchText", mask, request);
        } else {
            // Markets with an unsupported primary type can still carry an explicit market type.
            request.put(intent == null || intent == ExploreIntent.LOCAL_MARKETS ? "includedTypes" : "includedPrimaryTypes", types);
            // Secondary tags do not establish that a hotel or office is an activity.
            request.put("excludedPrimaryTypes", List.of("hotel", "corporate_office", "manufacturer"));
            response = client.post("https://places.googleapis.com/v1/places:searchNearby", mask, request);
        }
        List<PlaceCandidate> places = new ArrayList<>();
        for (var place : response.path("places")) {
            var candidate = acceptedNearby(place, origin, radiusMeters);
            if (candidate != null) places.add(candidate);
        }
        return places;
    }


    private PlaceCandidate acceptedNearby(JsonNode place, Coordinates origin, int radiusMeters) {
        String id = place.path("id").asText();
        String primary = place.path("primaryType").asText();
        List<String> types = new ArrayList<>();
        place.path("types").forEach(type -> types.add(type.asText()));
        if (!isOperational(place)) {
            TextSearchTrace.report(id, primary, types, "provider: businessStatus is not OPERATIONAL");
            return null;
        }
        if (!hasLocation(place)) {
            TextSearchTrace.report(id, primary, types, "provider: no location");
            return null;
        }
        var candidate = parseCandidate(place);
        boolean inside = origin.distanceMetersTo(candidate.coordinates()) <= radiusMeters;
        TextSearchTrace.report(id, primary, types, inside ? null : "provider: outside the search radius");
        return inside ? candidate : null;
    }

    @Override
    public List<PlaceCandidate> searchText(Coordinates origin, String query, int radiusMeters, int limit) {
        return searchText(origin, query, radiusMeters, limit, null);
    }

    private static final double METRES_PER_DEGREE = 111_320.0;

    /** Google's text search can only be restricted to a rectangle, so corners outside the circle are dropped by the radius check. */
    static Map<String, Object> restrictionRectangle(Coordinates centre, int radiusMeters) {
        double latitudeDegrees = radiusMeters / METRES_PER_DEGREE;
        double scale = Math.max(Math.cos(Math.toRadians(centre.latitude())), 0.01);
        double longitudeDegrees = radiusMeters / (METRES_PER_DEGREE * scale);
        return Map.of(
                "low", Map.of("latitude", Math.max(-90, centre.latitude() - latitudeDegrees),
                        "longitude", Math.max(-180, centre.longitude() - longitudeDegrees)),
                "high", Map.of("latitude", Math.min(90, centre.latitude() + latitudeDegrees),
                        "longitude", Math.min(180, centre.longitude() + longitudeDegrees)));
    }

    /** The type is only a bias, so one wrong type guess cannot empty the search; the caller checks results by purpose. */
    @Override
    public List<PlaceCandidate> searchText(Coordinates origin, String query, int radiusMeters, int limit, String placeType) {
        Map<String, Object> request = new HashMap<>();
        request.put("textQuery", query);
        request.put("pageSize", Math.min(limit, 20));
        if (placeType != null && !placeType.isBlank()) {
            request.put("includedType", placeType);
        }
        request.put("locationRestriction", Map.of("rectangle", restrictionRectangle(origin, radiusMeters)));
        var response = client.post("https://places.googleapis.com/v1/places:searchText", candidateMask, request);
        List<PlaceCandidate> found = new ArrayList<>();
        for (var place : response.path("places")) {
            String id = place.path("id").asText();
            String primary = place.path("primaryType").asText();
            List<String> types = new ArrayList<>();
            place.path("types").forEach(type -> types.add(type.asText()));
            // Areas and natural places are not businesses and have no business status.
            boolean areaWithoutStatus = place.path("businessStatus").isMissingNode()
                    && (AreaTypes.isArea(primary, types) || AreaTypes.isNaturalPlace(primary, types));
            if (!areaWithoutStatus && !isOperational(place)) {
                TextSearchTrace.report(id, primary, types, "provider: businessStatus is not OPERATIONAL ("
                        + (place.path("businessStatus").isMissingNode() ? "missing" : place.path("businessStatus").asText()) + ")");
                continue;
            }
            if (!hasLocation(place)) {
                TextSearchTrace.report(id, primary, types, "provider: no location");
                continue;
            }
            var candidate = parseCandidate(place);
            boolean inside = origin.distanceMetersTo(candidate.coordinates()) <= radiusMeters;
            TextSearchTrace.report(id, primary, types, inside ? null : "provider: outside the search radius");
            if (inside) found.add(candidate);
        }
        return found;
    }

    @Override
    public String placeName(String placeId) {
        var place = client.get("https://places.googleapis.com/v1/places/" + placeId, "id,displayName");
        return place.path("displayName").path("text").asText(null);
    }

    @Override
    public List<PlaceCandidate> nearbyAdditionalActivities(Coordinates origin, int radiusMeters, int limit,
            Set<ExplorePreference> represented) {
        List<String> types = new ArrayList<>();
        if (!represented.contains(ExplorePreference.CULTURE)) types.addAll(List.of("museum", "art_gallery", "cultural_center",
                "historical_place", "castle"));
        if (!represented.contains(ExplorePreference.FOOD)) types.addAll(List.of("cafe", "coffee_shop", "restaurant", "bakery",
                "food_court"));
        if (!represented.contains(ExplorePreference.OUTDOORS)) types.addAll(List.of("park", "botanical_garden", "garden", "plaza"));
        if (!represented.contains(ExplorePreference.SHOPPING)) types.addAll(List.of("market", "farmers_market", "flea_market",
                "shopping_mall", "book_store", "department_store"));
        if (!represented.contains(ExplorePreference.ENTERTAINMENT)) types.addAll(List.of("movie_theater", "performing_arts_theater",
                "bowling_alley", "amusement_center"));
        if (types.isEmpty()) return List.of();
        var body = Map.of("maxResultCount", Math.min(limit,20), "rankPreference", "POPULARITY", "includedPrimaryTypes", types,
                "locationRestriction", Map.of("circle",Map.of("center",Map.of("latitude",origin.latitude(),"longitude",origin.longitude()),
                        "radius",radiusMeters)));
        var response = client.post("https://places.googleapis.com/v1/places:searchNearby",candidateMask,body);
        List<PlaceCandidate> result = new ArrayList<>();
        for (var place : response.path("places")) {
            if (!isOperationalWithLocation(place)) continue;
            var candidate = parseCandidate(place);
            if (origin.distanceMetersTo(candidate.coordinates()) <= radiusMeters) result.add(candidate);
        }
        return List.copyOf(result);
    }

    @Override
    public PlaceCandidate candidate(String placeId) {
        if (!PlaceIds.isValid(placeId)) throw new IllegalArgumentException("Invalid candidate place identity");
        var place = client.get("https://places.googleapis.com/v1/places/" + placeId,
                "id,displayName,formattedAddress,location,googleMapsUri,types,primaryType,rating,userRatingCount,businessStatus,"
            + "currentOpeningHours,regularOpeningHours,priceLevel,timeZone,attributions,addressComponents");
        if (!isOperationalWithLocation(place))
            throw new ProviderUnavailableException("Selected candidate is unavailable or lacks verified coordinates");
        return parseCandidate(place);
    }
    private static boolean isOperational(JsonNode place) {
        return place.path("businessStatus").asText().equals("OPERATIONAL");
    }

    private static boolean hasLocation(JsonNode place) {
        var point = place.path("location");
        return point.path("latitude").isNumber() && point.path("longitude").isNumber();
    }

    private static boolean isOperationalWithLocation(JsonNode place) {
        return isOperational(place) && hasLocation(place);
    }

    private PlaceCandidate parseCandidate(JsonNode place) {
        var point = place.path("location");
            List<String> placeTypes = new ArrayList<>();
            place.path("types").forEach(type -> placeTypes.add(type.asText()));
            String primary = place.path("primaryType").asText();
            new Coordinates(point.path("latitude").asDouble(), point.path("longitude").asDouble());

            String name = place.path("displayName").path("text").asText();
            var intents = shoppingIntents(primary, placeTypes);
            var interests = interests(primary, placeTypes, intents);
            List<Attribution> attributions = new ArrayList<>();
            place.path("attributions").forEach(a -> attributions.add(new Attribution(a.path("provider").asText(),
                    a.path("providerUri").asText())));
            boolean ticketed = needsTicket(place.path("primaryType").asText(), placeTypes);
            return new PlaceCandidate(place.path("id").asText(), place.path("displayName").path("text").asText(),
                    place.path("formattedAddress").asText(), new Coordinates(point.path("latitude").asDouble(),
                    point.path("longitude").asDouble()), place.path("googleMapsUri").asText(), List.copyOf(placeTypes),
                    openingHours(place), null, null, ticketed, List.copyOf(attributions), place.path("primaryType").asText(),
                    place.path("rating").isNumber() ? place.path("rating").asDouble() : null,
                    place.path("userRatingCount").isNumber() ? place.path("userRatingCount").asInt() : null, interests, intents,
                        timeZone(place),
                    blankToNull(place.path("editorialSummary").path("text").asText(null)),
                    place.path("servesVegetarianFood").isBoolean() ? place.path("servesVegetarianFood").asBoolean() : null, false,
                    blankToNull(place.path("priceLevel").asText(null)),
                    addressPart(place, "neighborhood", "sublocality_level_1", "sublocality"));
    }

    private static final Set<String> OPEN_AIR_PRIMARY = Set.of("scenic_spot", "observation_deck", "park", "national_park", "state_park",
            "city_park", "plaza", "garden", "hiking_area", "beach", "picnic_ground", "playground", "dog_park", "marina");
    /** "tourist_attraction" is not here: Google gives it to nearly every landmark, so it says nothing about a ticket. */
    private static final Set<String> TICKETED_TYPES = Set.of("museum", "amusement_park", "aquarium", "zoo",
            "movie_theater", "performing_arts_theater", "concert_hall", "bowling_alley",
            "art_museum", "history_museum", "castle", "opera_house", "philharmonic_hall", "amphitheatre", "live_music_venue",
            "comedy_club", "stadium", "arena", "planetarium", "water_park", "roller_coaster", "ferris_wheel", "go_karting_venue",
            "miniature_golf_course", "ice_skating_rink", "ski_resort");

    static boolean needsTicket(String primaryType, List<String> types) {
        if (AreaTypes.isArea(primaryType, types)
                || AreaTypes.isRouteOrStreet(primaryType, types)
                || AreaTypes.isNaturalPlace(primaryType, types)) return false;
        if (primaryType != null && OPEN_AIR_PRIMARY.contains(primaryType)) return false;
        if (primaryType != null && !primaryType.isBlank()) return TICKETED_TYPES.contains(primaryType);
        return types.stream().anyMatch(TICKETED_TYPES::contains);
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    private static List<String> intentTypes(ExploreIntent intent) {
        return switch (intent) {
            case MALLS -> List.of("shopping_mall");
            case LOCAL_MARKETS -> List.of("market", "farmers_market", "flea_market");
            case FASHION -> List.of("clothing_store", "womens_clothing_store", "sportswear_store", "shoe_store", "jewelry_store");
            case ELECTRONICS -> List.of("electronics_store");
            case BOOKS_STATIONERY -> List.of("book_store");
        };
    }
    private static boolean overlaps(List<String> types, List<String> wanted) { return types.stream().anyMatch(wanted::contains); }
    private static Set<ExploreIntent> shoppingIntents(String primary, List<String> types) {
        // Secondary shops do not establish that a park, hotel or industrial site is a shopping destination.
        if (Set.of("park", "city_park", "garden", "botanical_garden", "national_park", "hotel", "lodging", "manufacturer",
                "corporate_office").contains(primary)) return Set.of();
        Set<ExploreIntent> result = EnumSet.noneOf(ExploreIntent.class);
        // Secondary tags and facilities do not establish the parent's category.
        for (var intent : ExploreIntent.values()) if (intentTypes(intent).contains(primary)) result.add(intent);
        if ((primary.isBlank() || Set.of("store", "establishment", "point_of_interest").contains(primary))
                && overlaps(types, intentTypes(ExploreIntent.LOCAL_MARKETS))
                && types.stream().allMatch(t -> Set.of("store", "establishment", "point_of_interest",
                        "market", "farmers_market", "flea_market").contains(t))) {
            // Explicit provider market evidence only; never inferred from a name.
            result.add(ExploreIntent.LOCAL_MARKETS);
        }
        return Set.copyOf(result);
    }
    static final Set<String> SIGHTSEEING_TYPES = PlaceTypeGroups.SIGHTSEEING;
    private static final Set<String> NON_ACTIVITY = Set.of("hotel", "lodging", "resort_hotel", "motel", "extended_stay_hotel", "inn",
            "guest_house", "corporate_office", "manufacturer", "business_center", "travel_agency", "real_estate_agency");
    static Set<ExplorePreference> interests(String primary, List<String> types, Set<ExploreIntent> intents) {
        if (NON_ACTIVITY.contains(primary)) return Set.of();
        if (primary.isBlank()) {
            if (types.stream().anyMatch(NON_ACTIVITY::contains)) return Set.of();
            Set<ExplorePreference> inferredFromProviderTypes = EnumSet.noneOf(ExplorePreference.class);
            for (String type : types) inferredFromProviderTypes.addAll(interests(type, List.of(type), intents));
            // Entertainment needs an identifiable venue, not a secondary label on an unknown business.
            inferredFromProviderTypes.remove(ExplorePreference.ENTERTAINMENT);
            return Set.copyOf(inferredFromProviderTypes);
        }
        Set<ExplorePreference> result = EnumSet.noneOf(ExplorePreference.class);
        if (!intents.isEmpty()
                || (primary.equals("department_store") || primary.equals("gift_shop"))) result.add(ExplorePreference.SHOPPING);
        if (primary.endsWith("restaurant") || Set.of("cafe", "coffee_shop", "tea_house", "bakery", "dessert_shop", "ice_cream_shop",
                "sandwich_shop", "meal_takeaway", "food_court").contains(primary)) result.add(ExplorePreference.FOOD);
        if (Set.of("museum", "art_gallery", "art_museum", "history_museum",
                "cultural_center").contains(primary)) result.add(ExplorePreference.CULTURE);
        if (Set.of("park", "city_park", "garden", "botanical_garden", "national_park", "hiking_area", "beach",
                "picnic_ground").contains(primary)) { result.add(ExplorePreference.OUTDOORS); result.add(ExplorePreference.RELAXATION); }
        if (SIGHTSEEING_TYPES.contains(primary) || AreaTypes.isAreaType(primary))
            result.add(ExplorePreference.SIGHTSEEING);
        if (Set.of("movie_theater", "performing_arts_theater", "bowling_alley", "amusement_center", "amusement_park", "video_arcade",
                "concert_hall", "comedy_club", "aquarium", "zoo").contains(primary)) result.add(ExplorePreference.ENTERTAINMENT);
        if (PlaceTypeGroups.WORSHIP.contains(primary)
                && overlaps(types,
                        List.of("tourist_attraction", "historical_landmark", "cultural_landmark"))) result.add(ExplorePreference.CULTURE);
        if (!result.isEmpty() && overlaps(types, List.of("tourist_attraction", "historical_landmark",
                "cultural_landmark"))) result.add(ExplorePreference.SIGHTSEEING);
        addInterestsFromPurposeLists(primary, result);
        // A restaurant in a hotel is FOOD, the hotel is not; a mall stays shopping.
        return Set.copyOf(result);
    }

    private static void addInterestsFromPurposeLists(String primary, Set<ExplorePreference> result) {
        if (PlaceTypeGroups.WORSHIP.contains(primary)) return;
        if (PlaceTypeGroups.PURPOSE_SIGHT.contains(primary)) {
            result.add(ExplorePreference.SIGHTSEEING);
            if (PlaceTypeGroups.MUSEUM_KINDS.contains(primary)) result.add(ExplorePreference.CULTURE);
        }
        if (InterestSearchMap.NIGHTLIFE_TYPES.contains(primary)
                && !PlaceTypeGroups.DRINKS_ONLY.contains(primary)) result.add(ExplorePreference.ENTERTAINMENT);
        if (InterestSearchMap.RELAXATION_TYPES.contains(primary))
            result.add(ExplorePreference.RELAXATION);
        if (PlaceTypeGroups.PURPOSE_NATURE.contains(primary)) {
            result.add(ExplorePreference.OUTDOORS);
            result.add(ExplorePreference.RELAXATION);
        }
        if (PlaceTypeGroups.PURPOSE_ENTERTAINMENT.contains(primary)) result.add(ExplorePreference.ENTERTAINMENT);
        if (PlaceTypeGroups.PURPOSE_ACTIVITY.contains(primary))
            result.add("spa".equals(primary) ? ExplorePreference.RELAXATION : ExplorePreference.ENTERTAINMENT);
        if (PlaceTypeGroups.PURPOSE_FOOD_OR_DRINK.contains(primary)) result.add(ExplorePreference.FOOD);
        if (PlaceTypeGroups.PURPOSE_SHOPPING.contains(primary)) result.add(ExplorePreference.SHOPPING);
    }

    private static final String DESTINATION_MASK =
            "id,displayName,formattedAddress,addressComponents,location,timeZone,googleMapsUri,attributions";
    @Override
    public List<PlaceDestination> findDestinations(DestinationQuery query) {
        String text = String.join(" ", Stream.of(query.name(), query.address(), query.locality())
                .filter(v -> v != null && !v.isBlank()).toList());
        if (text.isBlank()) return List.of();
        Map<String, Object> body = new HashMap<>();
        body.put("textQuery", text); body.put("pageSize", 5);
        if (query.coordinates() != null) body.put("locationBias", Map.of("circle", Map.of("center", Map.of(
                "latitude", query.coordinates().latitude(), "longitude", query.coordinates().longitude()), "radius", 1000)));
        var response = client.post("https://places.googleapis.com/v1/places:searchText",
                Arrays.stream(DESTINATION_MASK.split(",")).map(field -> "places." + field).collect(Collectors.joining(",")), body);
        List<PlaceDestination> results = new ArrayList<>();
        for (var place : response.path("places")) {
            var parsed = parseDestination(place);
            if (parsed != null) results.add(parsed);
        }
        return List.copyOf(results);
    }
    @Override
    public PlaceDestination destination(String placeId) {
        if (!PlaceIds.isValid(placeId)) throw new IllegalArgumentException("Invalid place identity");
        var result = parseDestination(client.get("https://places.googleapis.com/v1/places/" + placeId, DESTINATION_MASK));
        if (result == null || !placeId.equals(result.id())) throw new ProviderUnavailableException("Selected place details are incomplete");
        return result;
    }
    private PlaceDestination parseDestination(JsonNode place) {
        var point = place.path("location");
        if (place.path("id").asText().isBlank() || !point.path("latitude").isNumber() || !point.path("longitude").isNumber()) return null;
        List<Attribution> attribution = new ArrayList<>();
        place.path("attributions").forEach(a -> attribution.add(new Attribution(a.path("provider").asText(),
                a.path("providerUri").asText())));
        String zone = place.path("timeZone").path("id").asText();
        try { ZoneId.of(zone); } catch (DateTimeException exception) { zone = null; }
        return new PlaceDestination(place.path("id").asText(), place.path("displayName").path("text").asText(),
                place.path("formattedAddress").asText(), new Coordinates(point.path("latitude").asDouble(),
                        point.path("longitude").asDouble()),
                zone, place.path("googleMapsUri").asText(), List.copyOf(attribution),
                addressPart(place, "locality", "postal_town"), addressPart(place, "country"),
                addressPart(place, "neighborhood", "sublocality_level_1", "sublocality"));
    }

    /** A city is never worked out from other parts or from the time zone. */
    static String addressPart(JsonNode place, String... kinds) {
        for (String kind : kinds)
            for (var part : place.path("addressComponents"))
                for (var type : part.path("types"))
                    if (kind.equals(type.asText()) && !part.path("longText").asText().isBlank())
                        return part.path("longText").asText();
        return null;
    }

    private String timeZone(JsonNode place) {
        String value = place.path("timeZone").path("id").asText();
        return ZoneId.getAvailableZoneIds().contains(value) ? value : null;
    }

    static final int USUAL_HOURS_DAYS = 365;
    /** Google's current hours cover about a week; after that only the usual weekly hours are known. */
    private static final int CURRENT_HOURS_DAYS = 7;

    /** Ambiguous or non-existent local opening times are left unknown rather than guessed. */
    private OpeningHours openingHours(JsonNode place) {
        try {
            ZoneId zone = ZoneId.of(place.path("timeZone").path("id").asText());
            LocalDate today = LocalDate.now(zone);
            Instant from = today.atStartOfDay(zone).toInstant();
            Instant currentEnd = today.plusDays(CURRENT_HOURS_DAYS).atStartOfDay(zone).toInstant();
            List<OpeningInterval> intervals = new ArrayList<>(currentIntervals(place, zone, from, currentEnd));
            boolean haveCurrent = !intervals.isEmpty();
            Instant coverageStart = haveCurrent ? from : currentEnd;
            Instant coverageEnd = haveCurrent ? currentEnd : null;
            var usual = usualIntervals(place, zone, today.plusDays(CURRENT_HOURS_DAYS));
            if (usual != null) {
                intervals.addAll(usual.intervals());
                coverageEnd = usual.coveredUntil();
            }
            if (coverageEnd == null) return null;
            return new OpeningHours(coverageStart, coverageEnd, List.copyOf(intervals), currentEnd);
        } catch (RuntimeException unknownOrAmbiguousHours) {
            return null;
        }
    }

    private List<OpeningInterval> currentIntervals(JsonNode place, ZoneId zone, Instant from, Instant to) {
        var periods = place.path("currentOpeningHours").path("periods");
        if (!periods.isArray()) return List.of();
        List<OpeningInterval> intervals = new ArrayList<>();
        for (var period : periods) {
            var open = period.path("open");
            var close = period.path("close");
            if (periods.size() == 1 && close.isMissingNode() && open.path("day").asInt(-1) == 0
                    && open.path("hour").asInt(-1) == 0 && open.path("minute").asInt(0) == 0) {
                intervals.add(new OpeningInterval(from, to));
                continue;
            }
            try {
                Instant starts = pointTime(open, zone);
                Instant ends = pointTime(close, zone);
                if (!ends.isAfter(starts)) return List.of();
                intervals.add(new OpeningInterval(starts, ends));
            } catch (RuntimeException unknownTime) {
                return List.of();
            }
        }
        return intervals;
    }

    record UsualHours(List<OpeningInterval> intervals, Instant coveredUntil) {}

    UsualHours usualIntervals(JsonNode place, ZoneId zone, LocalDate firstDate) {
        var periods = place.path("regularOpeningHours").path("periods");
        if (!periods.isArray() || periods.isEmpty()) return null;
        LocalDate end = firstDate.plusDays(USUAL_HOURS_DAYS);
        List<OpeningInterval> intervals = new ArrayList<>();
        if (periods.size() == 1 && periods.get(0).path("close").isMissingNode()) {
            return new UsualHours(List.of(new OpeningInterval(firstDate.atStartOfDay(zone).toInstant(),
                end.atStartOfDay(zone).toInstant())),
                    end.atStartOfDay(zone).toInstant());
        }
        for (LocalDate date = firstDate; date.isBefore(end); date = date.plusDays(1)) {
            var found = periodsOn(periods, date, zone);
            if (found == null) return new UsualHours(intervals, date.atStartOfDay(zone).toInstant());
            intervals.addAll(found);
        }
        return new UsualHours(intervals, end.atStartOfDay(zone).toInstant());
    }

    private List<OpeningInterval> periodsOn(JsonNode periods, LocalDate date, ZoneId zone) {
        int googleDay = date.getDayOfWeek().getValue() % 7;
        List<OpeningInterval> found = new ArrayList<>();
        for (var period : periods) {
            var open = period.path("open");
            var close = period.path("close");
            if (open.path("day").asInt(-1) != googleDay) continue;
            int length = (close.path("day").asInt(googleDay) - googleDay + 7) % 7;
            Instant starts = localInstant(date, open, zone);
            Instant ends = localInstant(date.plusDays(length), close, zone);
            if (starts == null || ends == null) return null;
            if (ends.isAfter(starts)) found.add(new OpeningInterval(starts, ends));
        }
        return found;
    }

    private Instant localInstant(LocalDate date, JsonNode point, ZoneId zone) {
        var local = date.atTime(point.path("hour").asInt(), point.path("minute").asInt());
        var offsets = zone.getRules().getValidOffsets(local);
        return offsets.size() == 1 ? local.toInstant(offsets.getFirst()) : null;
    }

    private Instant pointTime(JsonNode point, ZoneId zone) {
        var date = point.path("date");
        LocalDateTime local = LocalDate.of(date.path("year").asInt(), date.path("month").asInt(),
                date.path("day").asInt()).atTime(point.path("hour").asInt(), point.path("minute").asInt());
        var offsets = zone.getRules().getValidOffsets(local);
        if (offsets.size() != 1) throw new IllegalArgumentException("Ambiguous opening-hour timestamp");
        return local.toInstant(offsets.getFirst());
    }
}
