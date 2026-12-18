package io.github.sakshi3027.ledger.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.github.sakshi3027.ledger.transfer.TransferException;

// every error goes out as RFC 7807 problem+json, so clients get one shape
@RestControllerAdvice
public class ErrorHandler {

    @ExceptionHandler(NotFoundException.class)
    ProblemDetail notFound(NotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    // the request was fine, the transfer just can't happen (not enough money,
    // wrong currency). retrying won't help, so 422 and not 5xx
    @ExceptionHandler(TransferException.class)
    ProblemDetail cantTransfer(TransferException e) {
        var p = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
        p.setTitle(e.reason().name().toLowerCase().replace('_', ' '));
        p.setProperty("reason", e.reason());
        return p;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
