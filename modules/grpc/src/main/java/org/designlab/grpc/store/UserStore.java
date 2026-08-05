package org.designlab.grpc.store;

import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory user store shared by the REST controller and the gRPC service.
 *
 * <p>Seeded deterministically so that payload sizes reported by the comparison runner are
 * reproducible across runs — a benchmark whose input changes every run tells you nothing.</p>
 */
@Component
public class UserStore {

    /** Fixed timestamp so seeded records are byte-identical on every run. */
    private static final long SEED_EPOCH_MILLIS = 1_750_000_000_000L;

    private final Map<Long, UserRecord> users = new ConcurrentHashMap<>();
    private final AtomicLong idSequence = new AtomicLong(0);

    @PostConstruct
    void seed() {
        PlanTier[] tiers = PlanTier.values();
        for (int i = 1; i <= 25; i++) {
            PlanTier tier = tiers[i % tiers.length];
            create("user-" + i,
                    "user" + i + "@designlab.example",
                    tier,
                    List.of("region:apac", "tier:" + tier.name().toLowerCase()));
        }
    }

    public UserRecord create(String name, String email, PlanTier plan, List<String> tags) {
        long id = idSequence.incrementAndGet();
        UserRecord record = new UserRecord(id, name, email, plan, List.copyOf(tags), SEED_EPOCH_MILLIS + id);
        users.put(id, record);
        return record;
    }

    public Optional<UserRecord> findById(long id) {
        return Optional.ofNullable(users.get(id));
    }

    /**
     * @param planFilter {@code null} means "no filter"
     * @param limit      non-positive means "no limit"
     */
    public List<UserRecord> find(PlanTier planFilter, int limit) {
        List<UserRecord> result = new ArrayList<>();
        // Iterate in id order so streaming output is stable and readable.
        for (long id = 1; id <= idSequence.get(); id++) {
            UserRecord record = users.get(id);
            if (record == null) {
                continue;
            }
            if (planFilter != null && record.plan() != planFilter) {
                continue;
            }
            result.add(record);
            if (limit > 0 && result.size() >= limit) {
                break;
            }
        }
        return result;
    }

    public int count() {
        return users.size();
    }
}
