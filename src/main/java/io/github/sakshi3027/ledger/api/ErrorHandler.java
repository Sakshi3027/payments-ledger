package io.github.sakshi3027.ledger.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import io.github.sakshi3027.ledger.hold.HoldException;
import io.github.sakshi3027.ledger.idempotency.IdempotencyConflictException;
import io.github.sakshi3027.ledger.transfer.TransferException;

// every error goes out as RFC 7807 problem+json, so clients get one shape
@RestControllerAdvice
public class ErrorHandler {

    /**
     * the problem for an error that will happen again on every retry (unknown
     * account, not enough money), null for anything else. idempotent requests
     * store these so a retry gets the same answer.
     */
    public static ProblemDetail finalProblem(RuntimeException e) {
        if (e instanceof NotFoundException nf) {
            return new ErrorHandler().notFound(nf);
        }
        if (e instanceof TransferException te) {
            return new ErrorHandler().cantTransfer(te);
        }
        if (e instanceof HoldException he) {
            return new ErrorHandler().holdRefused(he);
        }
        return null;
    }

    @ExceptionHandler(IdempotencyConflictException.class)
    ProblemDetail keyReused(IdempotencyConflictException e) {
        var p = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
        p.setTitle("idempotency key reused");
        return p;
    }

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

    @ExceptionHandler(HoldException.class)
    ProblemDetail holdRefused(HoldException e) {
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
