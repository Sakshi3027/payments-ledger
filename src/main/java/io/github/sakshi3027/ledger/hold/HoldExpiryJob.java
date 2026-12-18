package io.github.sakshi3027.ledger.hold;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** gives money back from holds nobody captured in time */
@Component
public class HoldExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(HoldExpiryJob.class);

    private final HoldService holds;

    public HoldExpiryJob(HoldService holds) {
        this.holds = holds;
    }

    @Scheduled(fixedDelayString = "${ledger.holds.expire-every:1m}")
    public void run() {
        int total = 0;
        int n;
        do {
            n = holds.expireOverdue(200); // small batches, short transactions
            total += n;
        } while (n == 200);
        if (total > 0) {
            log.info("expired {} holds", total);
        }
    }
}
