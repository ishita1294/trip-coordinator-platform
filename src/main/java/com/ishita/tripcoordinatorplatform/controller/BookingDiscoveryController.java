package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.request.BookingDiscoveryCriteria;
import com.ishita.tripcoordinatorplatform.response.BookingDiscoveryResult;
import com.ishita.tripcoordinatorplatform.service.BookingDiscoveryService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.*;

/** Read-only structured search. The signed-in user comes from authentication, not the request body. */
@RestController
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
@RequestMapping("/trips/{tripId}/reservations/discovery")
public class BookingDiscoveryController {
    private final CurrentUser current;
    private final BookingDiscoveryService discovery;
    public BookingDiscoveryController(CurrentUser current,BookingDiscoveryService discovery){this.current=current;this.discovery=discovery;}
    @PostMapping public BookingDiscoveryResult search(@PathVariable Long tripId,
            @RequestBody(required=false) BookingDiscoveryCriteria criteria){
        return discovery.search(tripId,criteria,current.require().getId());
    }
}
