package io.github.sakshi3027.ledger.statement;

import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@io.swagger.v3.oas.annotations.tags.Tag(name = "Statements", description = "Balance at a past moment and monthly statements")
public class StatementController {

    private final StatementService statements;

    public StatementController(StatementService statements) {
        this.statements = statements;
    }

    /** ?at=2026-03-01T00:00:00Z, the balance at that moment */
    @GetMapping("/accounts/{id}/balance")
    StatementService.BalanceAt balanceAt(@PathVariable UUID id, @RequestParam Instant at) {
        return statements.balanceAt(id, at);
    }

    /** /accounts/{id}/statements/2026-03, months in UTC */
    @GetMapping("/accounts/{id}/statements/{month}")
    StatementService.Statement monthly(@PathVariable UUID id, @PathVariable YearMonth month) {
        return statements.monthly(id, month);
    }
}
