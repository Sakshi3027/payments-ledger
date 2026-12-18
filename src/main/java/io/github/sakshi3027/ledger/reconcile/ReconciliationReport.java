package io.github.sakshi3027.ledger.reconcile;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** what the books looked like at one moment. clean() is the only acceptable answer */
public record ReconciliationReport(
        Instant checkedAt,
        long accounts,
        long transfers,
        long entries,
        List<BalanceMismatch> balanceMismatches,
        List<BalanceMismatch> heldMismatches,
        List<UUID> unbalancedTransfers,
        List<UUID> transfersWithWrongEntryCount,
        List<UUID> refundTotalsWrong,
        List<CurrencyTotal> currencyTotals) {

    /** cached balance (or held) on the account row vs what the entries (or open holds) add up to */
    public record BalanceMismatch(UUID account, long cached, long fromEntries) {
    }

    /** every currency's balances across all accounts, system ones included, must add up to 0 */
    public record CurrencyTotal(String currency, long total) {
    }

    public boolean clean() {
        return balanceMismatches.isEmpty() && heldMismatches.isEmpty() && unbalancedTransfers.isEmpty() && transfersWithWrongEntryCount.isEmpty()
                && refundTotalsWrong.isEmpty()
                && currencyTotals.stream().allMatch(t -> t.total() == 0);
    }
}
