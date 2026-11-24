package com.ishita.tripcoordinatorplatform.controller;

import com.ishita.tripcoordinatorplatform.service.CodedStatusException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CodedStatusErrorHandler {

    @ExceptionHandler(CodedStatusException.class)
    public ResponseEntity<ProblemDetail> coded(CodedStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).body(withCode(failure));
    }

    public static ProblemDetail withCode(CodedStatusException failure) {
        var body = ProblemDetail.forStatusAndDetail(failure.getStatusCode(), failure.getReason());
        body.setProperty("code", failure.code());
        return body;
    }
}
