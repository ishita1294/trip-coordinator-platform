package com.ishita.tripcoordinatorplatform.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record CreateTripProposalRequest(
        @NotBlank @Size(max = 255) String title,
        @NotNull LocalDateTime startDateTime,
        @NotNull LocalDateTime endDateTime,
        @NotBlank String timeZone,
        LocalDate decideBy,
        @Size(max = 255) @Pattern(regexp = "[A-Za-z0-9_-]+") String placeId,
        Long destinationId,
        @Size(max = 5) List<@Size(max = 300) String> warnings
) {
}
