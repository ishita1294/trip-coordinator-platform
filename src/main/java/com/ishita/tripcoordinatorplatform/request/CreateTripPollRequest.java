package com.ishita.tripcoordinatorplatform.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

public record CreateTripPollRequest(
        @NotNull LocalDateTime windowStart,
        @NotBlank String timeZone,
        @NotNull Instant decideBy,
        @NotNull Long destinationId,
        @NotNull List<@NotNull @Valid Option> options,
        @Size(max = 500) String note
) {
    public record Option(
            @NotBlank @Size(max = 255) @Pattern(regexp = "[A-Za-z0-9_-]+") String placeId,
            @NotNull LocalDateTime startDateTime,
            @NotNull LocalDateTime endDateTime,
            @Size(max = 5) List<@Size(max = 300) String> warnings
    ) {
    }
}
