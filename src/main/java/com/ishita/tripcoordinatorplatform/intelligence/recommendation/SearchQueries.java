package com.ishita.tripcoordinatorplatform.intelligence.recommendation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Plain words only, so a link, instruction or markup can never be sent to Google. */
public final class SearchQueries {
    public static final int MOST = 4;
    public static final int LONGEST = 60;
    private static final Pattern PLAIN_WORDS = Pattern.compile("^[\\p{L}\\p{N}][\\p{L}\\p{N} '&,-]{2,59}$");

    private SearchQueries() {}

    public static List<SearchIdea> cleanIdeas(List<SearchIdea> proposed) {
        List<SearchIdea> accepted = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (SearchIdea idea : proposed) {
            if (dropReason(idea, seen) == null) {
                accepted.add(new SearchIdea(tidy(idea), idea.purpose(), idea.placeType()));
                seen.add(tidy(idea).toLowerCase(Locale.ROOT));
            }
        }
        return accepted;
    }

    /** Uses the same checks as cleanIdeas, so the explanation never differs from what happens. */
    public static List<String> explain(List<SearchIdea> proposed) {
        List<String> reasons = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (SearchIdea idea : proposed) {
            String reason = dropReason(idea, seen);
            reasons.add(reason);
            if (reason == null) {
                seen.add(tidy(idea).toLowerCase(Locale.ROOT));
            }
        }
        return reasons;
    }

    private static String tidy(SearchIdea idea) {
        return idea.query() == null ? "" : idea.query().trim().replaceAll("\\s+", " ");
    }

    private static String dropReason(SearchIdea idea, List<String> seen) {
        String tidy = tidy(idea);
        if (idea.purpose() == null) return "unknown purpose";
        if (!idea.purpose().accepts(idea.placeType())) return labelReason(idea);
        if (tidy.length() > LONGEST) return "too long (over " + LONGEST + " characters)";
        if (!PLAIN_WORDS.matcher(tidy).matches()) return "not plain words";
        if (seen.contains(tidy.toLowerCase(Locale.ROOT))) return "repeat";
        return null;
    }

    private static String labelReason(SearchIdea idea) {
        String type = idea.placeType();
        boolean noType = SearchPurpose.NO_TYPE.equals(type);
        if (type == null || type.isBlank()) return "no place type";
        if (!noType && !SearchPurpose.allPlaceTypes().contains(type)) return "not a known place type";
        if (idea.purpose() == SearchPurpose.AREA) return "an area has no type";
        return noType ? "only an area or a nature search may have type none" : "type not allowed for this purpose";
    }
}
