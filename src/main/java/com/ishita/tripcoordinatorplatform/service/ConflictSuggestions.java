package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.ai.ConflictResolutionOption;
import com.ishita.tripcoordinatorplatform.model.ItineraryItem;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Component
public class ConflictSuggestions {

    public List<ConflictResolutionOption> suggest(ItineraryItem first, ItineraryItem second) {
        List<ConflictResolutionOption> options = new ArrayList<>();
        propose(first, second, options);
        propose(second, first, options);
        return options;
    }

    private void propose(ItineraryItem item, ItineraryItem other, List<ConflictResolutionOption> options) {
        // Time-constrained items have no modeled rescheduling bounds, and we do not guess them.
        if (!item.getFlexibility().canBeMovedFreely()
                || item.getStartDateTime() == null
                || other.getStartDateTime() == null) {
            return;
        }

        Duration duration = null;
        if (item.getEndDateTime() != null) {
            duration = Duration.between(item.getStartDateTime(), item.getEndDateTime());
        }
        if (duration != null && (duration.isZero() || duration.isNegative())) {
            return;
        }

        if (other.getEndDateTime() != null) {
            options.add(option(item, other.getEndDateTime(), duration,
                    "Move after the overlapping item, keeping the recorded duration."));
        }
        if (duration != null) {
            options.add(option(item, other.getStartDateTime().minus(duration), duration,
                    "Move before the overlapping item, keeping the recorded duration."));
        }
    }

    private ConflictResolutionOption option(ItineraryItem item, LocalDateTime start, Duration duration, String reason) {
        ConflictResolutionOption option = new ConflictResolutionOption();
        option.setItemId(item.getId());
        option.setProposedStartDateTime(start);
        if (duration == null) {
            option.setReason("Move after the overlapping item; the end time remains unknown.");
        } else {
            option.setProposedEndDateTime(start.plus(duration));
            option.setReason(reason);
        }
        option.setVerificationRequired(true);
        option.setVerificationReason("Check venue availability and travel time before applying this schedule change.");
        return option;
    }
}
