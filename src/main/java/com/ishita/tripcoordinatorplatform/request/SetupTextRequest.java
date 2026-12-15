package com.ishita.tripcoordinatorplatform.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record SetupTextRequest(@NotBlank @Size(max = 500) String text) {
}
