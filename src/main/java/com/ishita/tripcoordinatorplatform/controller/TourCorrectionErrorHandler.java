package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.service.TourCorrectionException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerMapping;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;

/**
 * Turns failures in the document-review and confirmation endpoints into replies a traveller can read.
 * Every failure is also written to the server log (status, code, plain reason, trip and document numbers, never document content)
 * so that the real cause can be found later; the screen only ever gets the plain message.
 */
@RestControllerAdvice(assignableTypes={TourCorrectionController.class,TravelDocumentController.class})
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
public class TourCorrectionErrorHandler {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(TourCorrectionErrorHandler.class);
    static final String GENERIC="We couldn't complete this step. Nothing was changed. Please try again, and contact support if it keeps happening.";

    /** Expected, explained failures such as "bookings outside the trip dates"; their extra facts are passed on for the screen. */
    @ExceptionHandler(TourCorrectionException.class)
    public ResponseEntity<ProblemDetail> expected(TourCorrectionException failure,HttpServletRequest request){
        record(failure.status().value(),failure.code(),failure.getMessage(),request);
        var response=error(failure.status(),failure.code(),failure.getMessage());
        failure.details().forEach((name,value)->response.getBody().setProperty(name,value));
        return response;
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> malformed(HttpServletRequest request){
        record(400,"INVALID_CORRECTION_REQUEST","Request body could not be read",request);
        return error(HttpStatus.BAD_REQUEST,"INVALID_CORRECTION_REQUEST","Supply a valid document-review request.");
    }
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ProblemDetail> scoped(ResponseStatusException failure,HttpServletRequest request){
        int status=failure.getStatusCode().value();
        String code=switch(status){case 401->"AUTHENTICATION_REQUIRED";case 403->"DOCUMENT_ACCESS_DENIED";case 404->"DOCUMENT_REVIEW_NOT_FOUND";case 409->"CORRECTION_REVIEW_STALE";default->"DOCUMENT_REVIEW_FAILED";};
        // Do not echo storage keys, source contents or implementation exception messages.
        String detail=switch(status){case 401->"Authentication is required.";case 403,404->"Document review is unavailable to this account.";case 409->"The document review changed. Reload before confirming.";default->GENERIC;};
        record(status,code,failure.getReason(),request);
        return error(failure.getStatusCode(),code,detail);
    }
    /** Writes one log line for a refused request: what failed and for which trip and document, but no document content. */
    private static void record(int status,String code,String reason,HttpServletRequest request){
        Object variables=request==null?null:request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        Map<?,?> ids=variables instanceof Map<?,?> map?map:Map.of();
        LOG.warn("Document request refused: status={}, code={}, reason={}, tripId={}, documentId={}",
                status,code,reason,ids.get("tripId"),ids.get("documentId"));
    }
    private ResponseEntity<ProblemDetail> error(HttpStatusCode status,String code,String detail){
        var body=ProblemDetail.forStatusAndDetail(status,detail);body.setProperty("code",code);
        return ResponseEntity.status(status).body(body);
    }
}
