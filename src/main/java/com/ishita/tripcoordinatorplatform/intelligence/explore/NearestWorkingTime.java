package com.ishita.tripcoordinatorplatform.intelligence.explore;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Predicate;

final class NearestWorkingTime {
    private static final Duration LONGEST_SEARCH = Duration.ofHours(24);

    private NearestWorkingTime() {}

    /** When an earlier and a later time are equally near, the later one is chosen (the traveller is not rushed). */
    static Optional<Instant> find(Instant chosen, Instant lowest, Instant highest, Predicate<Instant> works) {
        var last = highest.isBefore(lowest.plus(LONGEST_SEARCH)) ? highest : lowest.plus(LONGEST_SEARCH);
        Instant best = null;
        for (var mark = VisitTimes.roundUpToFiveMinutes(lowest); !mark.isAfter(last); mark = mark.plus(Duration.ofMinutes(5)))
            if (works.test(mark) && (best == null || closer(mark, best, chosen)))
                best = mark;
        return Optional.ofNullable(best);
    }

    private static boolean closer(Instant candidate, Instant best, Instant chosen) {
        var candidateGap = Duration.between(chosen, candidate).abs();
        var bestGap = Duration.between(chosen, best).abs();
        int order = candidateGap.compareTo(bestGap);
        return order < 0 || order == 0 && candidate.isAfter(best);
    }
}
