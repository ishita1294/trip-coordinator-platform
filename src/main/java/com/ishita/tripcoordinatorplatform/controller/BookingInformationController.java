package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.auth.CurrentUser;
import com.ishita.tripcoordinatorplatform.response.BookingInformation;
import com.ishita.tripcoordinatorplatform.service.BookingInformationService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
@RequestMapping("/trips/{tripId}/reservations/{reservationId}/information")
public class BookingInformationController {
    private final CurrentUser current;
    private final BookingInformationService information;
    public BookingInformationController(CurrentUser current,BookingInformationService information){this.current=current;
    this.information=information;}
    @GetMapping public BookingInformation get(@PathVariable Long tripId,@PathVariable Long reservationId){
        return information.read(tripId,reservationId,current.require().getId());
    }
}
