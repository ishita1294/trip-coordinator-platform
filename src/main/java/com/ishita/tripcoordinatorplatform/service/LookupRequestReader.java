package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.BookingScope;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.Call;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.DiscoverBookings;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.DiscoverTrips;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreGroup;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ExploreSearch;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ReadBooking;
import com.ishita.tripcoordinatorplatform.assistant.ReadOnlyAssistantTool.ReadItinerary;
import com.ishita.tripcoordinatorplatform.request.BookingDaySearch;
import com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria;
import com.openai.models.responses.ResponseFunctionToolCall;
import java.time.Instant;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

final class LookupRequestReader {
    private final JsonMapper json;

    LookupRequestReader(JsonMapper json) {
        this.json = json;
    }

    // Strict: no unknown or duplicate fields, no trailing text, no nulls for numbers, at most 20,000 characters.
    <T> T parse(String value, Class<T> type) {
        if (value == null || value.length() > 20_000)
            throw new IllegalArgumentException("Invalid response size");
        return json.readerFor(type).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT).readValue(value);
    }

    Call arguments(ResponseFunctionToolCall call, Instant asOf, String deviceTimeZone) {
        if (call.arguments() == null || call.arguments().length() > 20_000)
            throw new IllegalArgumentException("Invalid tool argument size");
        try {
            return switch (call.name()) {
            case "findTrips" -> new DiscoverTrips(parse(call.arguments(), TripDiscoveryService.Criteria.class));
            case "findBookings" -> {
                var node = json.readTree(call.arguments());
                if (!(node instanceof ObjectNode object))
                    throw new IllegalArgumentException("Expected object");
                var target = object.remove("tripId");
                Long trip = target == null || target.isNull() ? null : parse(target.toString(), Long.class);
                var scopeNode = object.remove("scope");
                BookingScope scope = scopeNode == null || scopeNode.isNull() ? BookingScope.TRIP
                        : parse(scopeNode.toString(), BookingScope.class);
                var dayNode = object.remove("daySearch");
                BookingDaySearch day = dayNode == null || dayNode.isNull() ? null
                        : parse(dayNode.toString(), BookingDaySearch.class).resolve(asOf, deviceTimeZone);
                var detailsNode = object.remove("includeDetails");
                if (detailsNode != null && !detailsNode.isNull() && !detailsNode.isBoolean())
                    throw new IllegalArgumentException("includeDetails must be boolean");
                boolean details = detailsNode != null && detailsNode.isBoolean() && detailsNode.asBoolean();
                flattenGroup(object, "dates");
                flattenGroup(object, "advanced");
                yield new DiscoverBookings(parse(object.toString(), BookingDiscoveryCriteria.class), trip, scope, day, details);
            }
            case "getBookingInformation" -> parse(call.arguments(), ReadBooking.class);
            case "explorePlaces" -> parse(call.arguments(), ExploreSearch.class);
            case "explorePlacesForEveryone" -> parse(call.arguments(), ExploreGroup.class);
            case "readItinerary" -> parse(call.arguments(), ReadItinerary.class);
            default -> throw new IllegalArgumentException("Unsupported tool");
            };
        } catch (BookingDaySearch.TimeZoneRequired missing) {
            throw missing;
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("Invalid structured arguments");
        }
    }

    private void flattenGroup(ObjectNode object, String group) {
        var node = object.remove(group);
        if (node == null || node.isNull())
            return;
        if (!(node instanceof ObjectNode fields))
            throw new IllegalArgumentException("Expected object");
        for (var name : fields.propertyNames()) {
            if (object.has(name))
                throw new IllegalArgumentException("Duplicate argument");
            object.set(name, fields.get(name));
        }
    }
}
