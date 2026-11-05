package com.ishita.tripcoordinatorplatform.service;

import com.ishita.tripcoordinatorplatform.repository.ReservationRepository;
import com.ishita.tripcoordinatorplatform.repository.TravelDocumentRepository;
import com.ishita.tripcoordinatorplatform.repository.TripRepository;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Builds the trip health report: loads the trip's data and runs {@link TripHealthChecks} on it, fresh on every request. */
@Service
public class TripHealthService {

    /** The report: whether anything needs attention, and each problem with its fix. */
    public record Report(boolean healthy, List<TripHealthChecks.Issue> issues) {}

    private final TripRepository trips;
    private final ReservationRepository reservations;
    private final TravelDocumentRepository documents;

    public TripHealthService(TripRepository trips, ReservationRepository reservations, TravelDocumentRepository documents) {
        this.trips = trips;
        this.reservations = reservations;
        this.documents = documents;
    }

    /** Works out the report for one trip; the caller has already checked that the user may see the trip. */
    @Transactional(readOnly = true)
    public Report report(Long tripId) {
        var trip = trips.findById(tripId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found"));
        var issues = TripHealthChecks.all(trip, reservations.findByTrip_Id(tripId),
                documents.findAllByTrip_IdOrderByUploadedAtDescIdDesc(tripId));
        return new Report(issues.isEmpty(), issues);
    }
}
