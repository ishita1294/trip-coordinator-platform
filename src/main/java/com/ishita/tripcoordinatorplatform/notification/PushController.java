package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RequestMapping("/me")
public class PushController {
    private final CurrentUser current;
    private final PushSubscriptions subscriptions;
    private final WebPushSender sender;

    public PushController(CurrentUser current, PushSubscriptions subscriptions, WebPushSender sender) {
        this.current = current;
        this.subscriptions = subscriptions;
        this.sender = sender;
    }

    public record Keys(@NotBlank @Size(max = 200) String p256dh, @NotBlank @Size(max = 100) String auth) {
    }

    public record SubscribeRequest(@NotBlank @Size(max = 2000) String endpoint, @NotNull @Valid Keys keys) {
    }

    public record UnsubscribeRequest(@NotBlank @Size(max = 2000) String endpoint) {
    }

    @GetMapping("/push/public-key")
    public Map<String, String> publicKey() {
        if (sender.publicKey().isBlank())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Push reminders are not set up");
        return Map.of("publicKey", sender.publicKey());
    }

    @PostMapping("/push-subscriptions")
    public ResponseEntity<Void> subscribe(@Valid @RequestBody SubscribeRequest request) {
        subscriptions.subscribe(current.require().getId(), request.endpoint(), request.keys().p256dh(), request.keys().auth());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/push-subscriptions/remove")
    public ResponseEntity<Void> unsubscribe(@Valid @RequestBody UnsubscribeRequest request) {
        subscriptions.unsubscribe(current.require().getId(), request.endpoint());
        return ResponseEntity.noContent().build();
    }
}
