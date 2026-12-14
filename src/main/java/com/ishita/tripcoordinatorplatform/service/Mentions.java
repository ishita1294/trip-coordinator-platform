package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.model.TripMember;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Mentions {

    private Mentions() {
    }

    // Only the people the new text mentions and the old text did not, so fixing a typo tells nobody twice.
    static List<TripMember> newlyMentioned(List<TripMember> members, TripMember author, String oldNote, String newNote) {
        List<TripMember> before = mentioned(members, author, oldNote);
        return mentioned(members, author, newNote).stream().filter(member -> !before.contains(member)).toList();
    }

    static List<TripMember> mentioned(List<TripMember> members, TripMember author, String note) {
        if (note == null) return List.of();
        List<TripMember> found = new ArrayList<>();
        String rest = note;
        // Longest names first, and each mention is blanked once found, so "@Alex Smith" is not also "@Alex".
        for (TripMember member : members.stream().sorted(Comparator.comparingInt(Mentions::nameLength).reversed()).toList()) {
            Matcher mention = mentionPattern(member).matcher(rest);
            if (mention.find()) {
                found.add(member);
                rest = mention.replaceAll(" ");
            }
        }
        found.removeIf(member -> member.getId().equals(author.getId()));
        return found;
    }

    private static int nameLength(TripMember member) {
        return member.getUser().getDisplayName().length();
    }

    private static Pattern mentionPattern(TripMember member) {
        return Pattern.compile("(?<!\\S)@" + Pattern.quote(member.getUser().getDisplayName()) + "(?![\\p{L}\\p{N}])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    static String savedNote(String note) {
        return note == null || note.isBlank() ? null : note.strip();
    }
}
