package com.ishita.tripcoordinatorplatform.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.LocalDateTime;

public record CreateTripProposalRequest(
        @NotBlank @Size(max = 255) String title,
        @NotNull LocalDateTime startDateTime,
        @NotNull LocalDateTime endDateTime,
        @NotBlank String timeZone,
        LocalDate decideBy
) {
}
