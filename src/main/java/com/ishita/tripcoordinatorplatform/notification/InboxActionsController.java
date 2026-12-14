package com.ishita.tripcoordinatorplatform.notification;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class InboxActionsController {
    private final CurrentUser current;
    private final InboxActionsService actions;

    public InboxActionsController(CurrentUser current, InboxActionsService actions) {
        this.current = current;
        this.actions = actions;
    }

    @GetMapping("/me/actions")
    public List<InboxAction> waitingOn() {
        return actions.waitingOn(current.require());
    }
}
