package com.ishita.tripcoordinatorplatform.service;

final class AnswerError extends RuntimeException {
    final String code;

    AnswerError(String code) {
        super(code);
        this.code = code;
    }
}
