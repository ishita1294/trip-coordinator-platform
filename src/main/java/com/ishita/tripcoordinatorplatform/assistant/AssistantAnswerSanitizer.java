package com.ishita.tripcoordinatorplatform.assistant;

import java.util.regex.Pattern;

/**
 * Cleans the assistant's answer text before it is saved and shown.
 * <p>
 * Why it exists: the app's own database numbers (such as "Booking #30" or "document #59") and "Sources:" lines mean
 * nothing to a traveller. Sources are shown as small labels beside the answer, built by the server from the structured
 * source list. The AI model sometimes writes these numbers or its own "Sources:" line into the answer anyway, so this
 * class removes them as a safety net on top of the instructions.
 */
public final class AssistantAnswerSanitizer {
    private AssistantAnswerSanitizer() {}

    /** A line the model wrote that starts with "Source:" or "Sources:", removed completely. */
    private static final Pattern SOURCES_LINE=Pattern.compile("(?im)^[ \\t>*_-]*\\**sources?\\**\\s*:.*(?:\\R|\\z)");
    /** A bracket or parenthesis whose text mentions an internal number, e.g. "(Booking #30 – original document #59)". */
    private static final Pattern BRACKETED=Pattern.compile(
            "\\s*[(\\[][^()\\[\\]]*\\b(?:booking|reservation|document|trip|source)s?\\s*(?:id\\s*)?#\\s*\\d+[^()\\[\\]]*[)\\]]",
            Pattern.CASE_INSENSITIVE);
    /** An internal number such as "Booking #30", "document #59, booking 3" or "reservationId 30". */
    private static final Pattern INTERNAL_ID=Pattern.compile(
            "\\b(?:booking|reservation|document|trip|source)s?\\s*(?:id\\s*[:=]?\\s*\\d+|#\\s*\\d+(?:\\s*,\\s*(?:booking|reservation)\\s+\\d+)?)",
            Pattern.CASE_INSENSITIVE);
    /** Dangling separators left behind after a removal, such as " —" or "()" at the end of a line. */
    private static final Pattern LEFTOVER=Pattern.compile("(?m)[ \\t]*(?:[—–-]\\s*)+$|\\(\\s*\\)|\\[\\s*\\]");

    /**
     * Returns the answer without internal numbers or a model-written "Sources:" line, or {@code null} when nothing
     * useful would be left (empty, or more than 60% of the real sentence text, not counting a "Sources:" line, had to be removed), so the caller can fail the turn
     * instead of showing a broken sentence.
     */
    public static String clean(String answer){
        if(answer==null || answer.isBlank())return null;
        String text=SOURCES_LINE.matcher(answer).replaceAll("");
        int withoutFooter=text.strip().length();
        text=BRACKETED.matcher(text).replaceAll("");
        text=INTERNAL_ID.matcher(text).replaceAll("");
        text=LEFTOVER.matcher(text).replaceAll("");
        text=text.replaceAll("[ \\t]{2,}"," ").replaceAll("[ \\t]+([,.;:!?])","$1").replaceAll("(?m)[ \\t]+$","")
                .replaceAll("\\n{3,}","\n\n").strip();
        if(letters(text)<3 || text.length()*5<withoutFooter*2)return null;
        return text;
    }

    /**
     * Removes the server-added "Sources:" footer from an earlier answer before it is shown to the model as history.
     * Why: the model copies what it sees, so leaving old footers in the history teaches it to write its own.
     */
    public static String withoutSourcesFooter(String earlierAnswer){
        return earlierAnswer==null?null:SOURCES_LINE.matcher(earlierAnswer).replaceAll("").strip();
    }

    /** True when the text still contains a database number or a "Sources:" line; used by tests and the evaluation. */
    public static boolean containsInternalReferences(String answer){
        return answer!=null && (SOURCES_LINE.matcher(answer).find() || INTERNAL_ID.matcher(answer).find());
    }

    private static long letters(String text){return text.chars().filter(Character::isLetter).count();}
}
