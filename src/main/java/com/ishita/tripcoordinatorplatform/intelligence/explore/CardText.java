package com.ishita.tripcoordinatorplatform.intelligence.explore;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The one place that says what a card may contain: the AI is told INSTRUCTIONS and the code checks what it can (clean). */
final class CardText {
    private CardText() {}

    static final String INSTRUCTIONS = "For each ID also write a note, the \"why it suits you\" line of its card: ONE sentence, "
            + "at most 25 words, talking to the traveller as \"you\", in plain, warm words, about why THIS place suits THIS "
            + "traveller. The card already shows the place's name, kind, rating and how far it is, so never repeat those. "
            + "Use a real fact: editorialSummary, types, or foundBySearch (the search made for this traveller from their trip notes: "
            + "it is a real reason, so a place found by \"scenic viewpoint\" may get \"You said you love viewpoints\"). Link the place "
            + "to something the traveller wrote in their wishes or preferences ONLY when the supplied facts clearly show the place is "
            + "that thing; never stretch a detail to make a link (a shopping centre with a panoramic lift is not a viewpoint). When "
            + "nothing clearly matches, just describe the place plainly from its summary or types; never invent facts. "
            + "Never mention: travel time or distance, opening hours, admission or the route (the card shows those); how the place "
            + "was found, any search or interest as if talking about our system (say what the place is for this traveller, never how "
            + "it was found); descriptions, data, facts, summaries, sources or anything \"supplied\"; what is missing or unknown; "
            + "the kind of place on its own (\"this restaurant is a place to eat\", \"when you feel like exploring food\"); or "
            + "filler and comparisons with other places (\"another ...\", \"you could visit this ...\", \"fits the bill\", "
            + "\"worth considering\", \"offers a chance to enjoy ...\"); anything about checks (\"the visit needs checking first\"); "
                + "and status words about our own checks, such as \"conditional\", \"unverified\" or \"remains to be verified\" (\"its "
                + "visit remains conditional\"). Do not write about "
            + "vegetarian or vegan menus either: the card has its own tag for that. Do not start more than one note with the "
            + "same words in this list (not \"You love\", \"You enjoy\" or \"You like\" twice): vary how the notes begin. "
            + "If there is nothing real to say, return an empty note, never a placeholder. "
            + "Also decide whether the place clashes with the traveller's wishes: put its ID in clashes only when the supplied "
            + "facts clearly show the place goes against what the traveller wrote in their wishes (not the line starting \"Saved "
                + "preferences:\"), for example "
            + "a museum when they wrote no museums, or a large museum when they wrote not big museums; then the note says in one "
            + "sentence why it is left out. When a wish is qualified (\"not big museums\") and the facts do not show the place "
            + "is big, leave it out of clashes and let the note say why it still fits, in natural words such as \"a small ruined "
            + "church, not a big museum\", never \"described as big\". Never invent a size: use only editorialSummary and types. When you "
            + "cannot tell, or are in doubt, leave it out of clashes. ";

    /** The rule is about 25 words; slack avoids losing good notes. */
    static final int MAX_NOTE_WORDS = 30;
    static final int MIN_NOTE_WORDS = 4;

    /** Matched precisely, so a lone word like "relaxed" does not catch a good sentence. */
    private static final Pattern BREAKS_A_RULE = Pattern.compile(String.join("|",
            "\\b\\d+\\s*(?:-\\s*\\d+\\s*)?(?:minutes?|mins?|hours?|km|kilomet(?:re|er)s?|metres?|meters?|miles?)\\b",
            "\\bfrom your start\\b", "\\b(?:minutes?|mins?) (?:away|on foot|by (?:foot|car|transit)|walk)\\b",
            "\\b(?:short|quick|long) (?:walk|drive|ride)\\b",
            "\\bopening (?:hours|times)\\b", "\\bopens? (?:at|until|from|daily|late|early)\\b", "\\bclos(?:es|ed|ing) (?:at|on|for)\\b",
            "\\badmission\\b", "\\bentry (?:fee|price|ticket)s?\\b", "\\btickets?\\b", "\\bthe route\\b",
            "\\bfound (?:through|by|from|via|with|using)\\b", "\\bwas found\\b", "\\bsearch(?:ed|es|ing)?\\b",
            "\\bcame up\\b", "\\b(?:through|from|via) (?:that|this|your) interests?\\b",
            "\\bdescribed as\\b", "\\bdescriptions?\\b", "\\bsupplied\\b", "\\bprovided\\b", "\\bdata\\b",
            "\\b(?:the|its|these) facts?\\b", "\\bsources\\b", "\\bsummary\\b",
            "\\bdoes(?: not|n't) (?:say|state|establish|show|specify|mention|list|give)\\b",
                "\\bno (?:further |more )?(?:details|information|info)\\b",
            "\\b(?:unknown|unclear|unverified)\\b",
            "\\bwhen you feel like\\b", "\\bis a place to (?:eat|visit|see|go|stay)\\b", "\\bthis (?:tourist )?attraction\\b",
            "\\b(?:you )?(?:could|can) (?:visit|add|see|stop at) this\\b",
            "\\b(?:have|has|is|here is|here's|there is|there's|yet|just) another\\b", "\\banother (?:one|option|choice|of)\\b",
            "\\bone more\\b",
            "\\bfits the bill\\b", "\\b(?:visit|place|it|this)(?: still)? (?:remains?|stays?|is) (?:conditional|unverified|unconfirmed)\\b",
            "\\bremains? (?:conditional|unverified|unconfirmed|to be (?:verified|confirmed|checked))\\b", "\\bworth considering\\b",
                "\\boffers? a chance to enjoy\\b", "\\bneeds? checking\\b"),
            Pattern.CASE_INSENSITIVE);

    private static final Pattern CLAUSE_BREAK = Pattern.compile(
            "(?:[,;:]|\\s[-–—]\\s)\\s*(?:(?:and|though|although|but|while|which|because|rather than)\\b\\s*)?"
                    + "|\\s(?:and|though|although|but|while|which|because|rather than)\\b\\s*", Pattern.CASE_INSENSITIVE);

    private static final Pattern NOTES_LINK_ONLY = Pattern.compile(
            "^you (?:said|mentioned|wrote|noted|told us|asked|love|like|enjoy)\\b", Pattern.CASE_INSENSITIVE);


    /** The first clause is the point: if it breaks a rule the whole sentence goes; a later clause is just cut. */
    static String clean(String note) {
        String tidy = withoutBrokenClauses(note);
        return tidy == null || wordCount(tidy) > MAX_NOTE_WORDS ? null : tidy;
    }

    private static String withoutBrokenClauses(String note) {
        if (note == null || note.isBlank()) return null;
        String text = note.strip();
        List<String> clauses = clausesOf(text);
        if (BREAKS_A_RULE.matcher(clauses.getFirst()).find()) return null;
        List<String> kept = clauses.stream().filter(clause -> !BREAKS_A_RULE.matcher(clause).find()).toList();
        String ending = text.matches(".*[.!?]$") ? text.substring(text.length() - 1) : "";
        if (kept.size() == clauses.size()) return text;
        String result = String.join("", kept).strip();
        if (wordCount(result) < MIN_NOTE_WORDS) return null;
        if (kept.size() == 1 && NOTES_LINK_ONLY.matcher(result).find()) return null;
        return Character.toUpperCase(result.charAt(0)) + result.substring(1) + (ending.isEmpty() ? "." : ending);
    }

    private static List<String> clausesOf(String text) {
        String body = text.replaceAll("[.!?]+$", "");
        List<String> clauses = new ArrayList<>();
        Matcher breaks = CLAUSE_BREAK.matcher(body);
        int start = 0;
        while (breaks.find()) {
            if (breaks.start() == 0) continue;
            clauses.add(body.substring(start, breaks.start()));
            start = breaks.start();
        }
        clauses.add(body.substring(start));
        return clauses;
    }

    private static int wordCount(String text) {
        return text.isBlank() ? 0 : text.strip().split("\\s+").length;
    }

}
