package io.github.sakshi3027.ledger.tenant;

import java.util.Optional;
import java.util.UUID;

/**
 * who the current request is acting for. set by ApiKeyFilter for every api
 * request and cleared after it. code with no tenant set (background jobs,
 * tests calling services directly) acts as the default tenant.
 */
public final class Tenant {

    public static final UUID DEFAULT = new UUID(0, 0);

    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

    private Tenant() {
    }

    public static Optional<UUID> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    /** the tenant to write new rows under */
    public static UUID currentOrDefault() {
        return current().orElse(DEFAULT);
    }

    /** true if the current request may see a row owned by tenant */
    public static boolean canSee(UUID owner) {
        return current().map(owner::equals).orElse(true);
    }

    /** runs work as tenant, then puts back whatever was there before */
    public static <T> T as(UUID tenant, java.util.function.Supplier<T> work) {
        var before = CURRENT.get();
        CURRENT.set(tenant);
        try {
            return work.get();
        } finally {
            if (before == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(before);
            }
        }
    }

    static void set(UUID tenant) {
        CURRENT.set(tenant);
    }

    static void clear() {
        CURRENT.remove();
    }
}
