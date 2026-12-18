package io.github.sakshi3027.ledger.reconcile;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.sakshi3027.ledger.api.NotFoundException;

@RestController
@io.swagger.v3.oas.annotations.tags.Tag(name = "Admin", description = "Reconciliation, needs the admin token")
@RequestMapping("/admin/reconciliation")
public class ReconciliationController {

    private final ReconciliationJob job;

    public ReconciliationController(ReconciliationJob job) {
        this.job = job;
    }

    /** run one now, e.g. after a deploy or a manual fix */
    @PostMapping
    ReconciliationReport runNow() {
        return job.runAndRecord();
    }

    @GetMapping(value = "/latest", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<String> latest() {
        return ResponseEntity.ok(job.latest().orElseThrow(() -> new NotFoundException("no reconciliation has run yet")));
    }
}
