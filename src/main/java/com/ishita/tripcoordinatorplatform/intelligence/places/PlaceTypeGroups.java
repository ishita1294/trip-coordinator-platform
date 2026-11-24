package com.ishita.tripcoordinatorplatform.intelligence.places;

import java.util.List;
import java.util.Set;

/** One home for the type lists, shared by the nearby search and the check of the AI's ideas, so they cannot drift apart. */
public final class PlaceTypeGroups {
    private PlaceTypeGroups() {}

    public static final List<String> MUSEUMS = List.of("museum", "art_gallery");

    public static final List<String> LANDMARKS =
            List.of("tourist_attraction", "historical_landmark", "cultural_landmark", "observation_deck");

    public static final Set<String> SIGHTSEEING = Set.of("tourist_attraction", "historical_landmark", "historical_place",
            "cultural_landmark", "monument", "castle", "observation_deck", "scenic_spot", "visitor_center", "ferris_wheel", "plaza",
            "fountain", "sculpture");

    public static final List<String> FOOD = List.of("cafe", "restaurant", "coffee_shop", "bakery", "food_court", "dessert_shop",
            "ice_cream_shop");

    public static final List<String> SHOPPING = List.of("shopping_mall", "department_store", "clothing_store", "womens_clothing_store",
            "sportswear_store", "book_store", "market", "farmers_market", "flea_market", "jewelry_store", "shoe_store",
            "electronics_store", "gift_shop");

    public static final List<String> PARK = List.of("park");

    public static final List<String> ENTERTAINMENT = List.of("movie_theater", "performing_arts_theater", "bowling_alley",
            "amusement_center", "amusement_park", "video_arcade", "concert_hall");

    // The lists below only check the AI's search ideas; a type in none of them is not a trip activity, so an idea with it is dropped.

    public static final List<String> PURPOSE_SIGHT = List.of("museum", "art_museum", "history_museum", "art_gallery",
            "tourist_attraction", "historical_landmark", "historical_place", "cultural_landmark", "cultural_center", "monument", "castle",
            "sculpture", "fountain", "plaza", "observation_deck", "visitor_center", "planetarium", "church", "hindu_temple",
            "buddhist_temple", "mosque", "synagogue", "shinto_shrine");

    public static final List<String> PURPOSE_NATURE = List.of("park", "city_park", "national_park", "state_park", "garden",
            "botanical_garden", "hiking_area", "picnic_ground", "wildlife_park", "wildlife_refuge", "nature_preserve", "beach", "island",
            "lake", "river", "mountain_peak", "woods", "scenic_spot", "marina", "vineyard");

    public static final List<String> PURPOSE_ENTERTAINMENT = List.of("performing_arts_theater", "concert_hall", "opera_house",
            "philharmonic_hall", "amphitheatre", "live_music_venue", "comedy_club", "movie_theater", "night_club", "karaoke", "casino",
            "zoo", "aquarium", "planetarium", "amusement_park", "amusement_center", "water_park", "roller_coaster", "ferris_wheel",
            "bowling_alley", "video_arcade", "miniature_golf_course", "go_karting_venue");

    public static final List<String> PURPOSE_ACTIVITY = List.of("adventure_sports_center", "stadium", "arena", "golf_course",
            "ski_resort", "ice_skating_rink", "sports_activity_location", "fishing_charter", "cycling_park", "skateboard_park",
            "paintball_center", "off_roading_area", "spa", "tour_agency");

    public static final List<String> PURPOSE_FOOD_OR_DRINK = List.of("restaurant", "vegetarian_restaurant", "vegan_restaurant", "cafe",
            "coffee_shop", "coffee_roastery", "coffee_stand", "tea_house", "bakery", "pastry_shop", "cake_shop", "bagel_shop", "donut_shop",
            "dessert_shop", "dessert_restaurant", "ice_cream_shop", "chocolate_shop", "chocolate_factory", "confectionery", "candy_store",
            "juice_shop", "acai_shop", "deli", "sandwich_shop", "salad_shop", "noodle_shop", "snack_bar", "diner", "bistro", "cafeteria",
            "food_court", "breakfast_restaurant", "brunch_restaurant", "buffet_restaurant", "family_restaurant", "fast_food_restaurant",
            "fine_dining_restaurant", "cat_cafe", "dog_cafe", "bar", "pub", "irish_pub", "gastropub", "wine_bar", "cocktail_bar",
            "lounge_bar", "sports_bar", "hookah_bar", "bar_and_grill", "beer_garden", "brewery", "brewpub", "winery");

    public static final List<String> PURPOSE_SHOPPING = List.of("shopping_mall", "department_store", "market", "farmers_market",
            "flea_market", "book_store", "gift_shop", "clothing_store", "womens_clothing_store", "sportswear_store", "shoe_store",
            "jewelry_store", "cosmetics_store", "thrift_store", "toy_store", "tea_store", "home_goods_store", "electronics_store");

    /** A gastropub or bar and grill serve food, so they are not here. */
    public static final Set<String> DRINKS_ONLY = Set.of("bar", "pub", "irish_pub", "wine_bar", "cocktail_bar", "lounge_bar",
            "sports_bar", "hookah_bar", "beer_garden", "brewery", "brewpub", "winery");

    public static final Set<String> DRINK_FOCUSED = Set.of("coffee_shop", "coffee_stand", "tea_house", "juice_shop");

    /** By themselves not sights: they count only with a landmark or attraction tag. */
    public static final Set<String> WORSHIP = Set.of("church", "hindu_temple", "buddhist_temple", "mosque", "synagogue", "shinto_shrine");

    public static final Set<String> MUSEUM_KINDS = Set.of("museum", "art_gallery", "art_museum", "history_museum", "cultural_center");

    public static boolean isPurposeType(String type) {
        return PURPOSE_SIGHT.contains(type) || PURPOSE_NATURE.contains(type) || PURPOSE_ENTERTAINMENT.contains(type)
                || PURPOSE_ACTIVITY.contains(type) || PURPOSE_FOOD_OR_DRINK.contains(type) || PURPOSE_SHOPPING.contains(type);
    }

    /** A sight or shop with a food tag is not food: the main type must belong to no other purpose's list. */
    public static boolean isFoodOrDrinkPlace(PlaceCandidate place) {
        String main = place.primaryType();
        boolean hasMain = main != null && !main.isBlank();
        if (hasMain && PURPOSE_FOOD_OR_DRINK.contains(main)) return true;
        if (!hasMain && place.types().stream().anyMatch(PURPOSE_FOOD_OR_DRINK::contains)) return true;
        boolean generalTag = place.types().contains("restaurant") || place.types().contains("food");
        return generalTag && !(hasMain && inAnotherPurpose(main));
    }

    private static boolean inAnotherPurpose(String type) {
        return PURPOSE_SIGHT.contains(type) || PURPOSE_NATURE.contains(type) || PURPOSE_ENTERTAINMENT.contains(type)
                || PURPOSE_ACTIVITY.contains(type) || PURPOSE_SHOPPING.contains(type);
    }
}
