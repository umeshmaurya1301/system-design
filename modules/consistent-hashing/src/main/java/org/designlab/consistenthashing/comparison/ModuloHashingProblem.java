package org.designlab.consistenthashing.comparison;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Demonstrates the catastrophic key remapping that occurs with simple modulo hashing
 * when the node count changes.
 *
 * <p>This is the WHY behind consistent hashing. Read this before ConsistentHashingSolution.</p>
 *
 * <p>Run order: 2 (after BasicHashingDemo, before ConsistentHashingSolution).</p>
 */
@Component
@Order(2)
public class ModuloHashingProblem implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(ModuloHashingProblem.class);

    // 1000 synthetic keys representing real workload (user IDs, session keys, product IDs).
    // Using String keys with known prefix/suffix mix for realistic hash distribution.
    private static final List<String> KEYS = buildKeys();

    @Override
    public void run(String... args) {
        log.info("");
        log.info("══════════════════════════════════════════════════════════");
        log.info(" PROBLEM: Modulo Hashing — What happens when you scale?");
        log.info("══════════════════════════════════════════════════════════");

        // ── Scenario: 3-node cache cluster ──────────────────────────────
        int nodesBefore = 3;
        Map<String, Integer> routingBefore = routeAll(KEYS, nodesBefore);
        Map<Integer, Long> distributionBefore = countPerNode(routingBefore, nodesBefore);

        log.info("Step 1: 3-node cluster. Key distribution:");
        distributionBefore.forEach((node, count) ->
                log.info("  node{}: {} keys", node, count));

        // ── Scale out: add 1 node → now 4 nodes ─────────────────────────
        // This is routine: a cache cluster growing from 3 → 4 servers.
        int nodesAfter = 4;
        Map<String, Integer> routingAfter = routeAll(KEYS, nodesAfter);

        // ── Count remapped keys ──────────────────────────────────────────
        long remapped = KEYS.stream()
                .filter(k -> !routingBefore.get(k).equals(routingAfter.get(k)))
                .count();
        double pct = remapped * 100.0 / KEYS.size();

        log.info("Step 2: Added 1 node (now 4 total).");
        log.info("Result: {}/{} keys remapped ({}%)", remapped, KEYS.size(), String.format("%.1f", pct));
        log.info("");
        log.info(">>> IMPACT: ~{}% of cache keys are now cache MISSES.", Math.round(pct));
        log.info(">>> Every miss hits the database. With 1000 cache keys,");
        log.info(">>> ~{} requests slam the DB simultaneously.", Math.round(pct * 10));
        log.info(">>> This is a cache stampede. Systems have gone down over this.");
        log.info("");

        // ── Why is it ~75%? ─────────────────────────────────────────────
        // With N=3 → N=4:
        //   key routes to (hash % 3) before, (hash % 4) after.
        //   They match only when hash % 3 == hash % 4.
        //   In range [0, LCM(3,4)=12): only h=0,1,2 satisfy this → 3/12 = 25% stay.
        //   So 75% get remapped. This holds asymptotically for any key distribution.
        log.info("Why ~75%? Going from N=3 to N=4:");
        log.info("  hash(key) % 3 == hash(key) % 4 only for ~1/N of keys.");
        log.info("  Exactly 3/12 keys (25%) stay on the same node.");
        log.info("  The other 75% move. Adding ONE node reshuffles three-quarters of your data.");
        log.info("");
        log.info(">>> See ConsistentHashingSolution for how consistent hashing limits this to ~25%.");
        log.info("══════════════════════════════════════════════════════════");
    }

    /**
     * Routes all keys using modulo hashing.
     *
     * <p><b>WRONG for production use.</b> This is intentionally broken — it's here
     * to show why you can't use {@code hash(key) % nodeCount} at scale.</p>
     */
    public static Map<String, Integer> routeAll(List<String> keys, int nodeCount) {
        Map<String, Integer> result = new HashMap<>();
        for (String key : keys) {
            // Math.abs handles negative hashCode; Long.MIN_VALUE edge case is acceptable
            // in this demo context (we're not defending production code here).
            result.put(key, Math.abs(key.hashCode()) % nodeCount);
        }
        return result;
    }

    private static Map<Integer, Long> countPerNode(Map<String, Integer> routing, int nodeCount) {
        Map<Integer, Long> counts = new HashMap<>();
        for (int i = 0; i < nodeCount; i++) counts.put(i, 0L);
        routing.values().forEach(node -> counts.merge(node, 1L, Long::sum));
        return counts;
    }

    static List<String> buildKeys() {
        return IntStream.range(0, 1000)
                .mapToObj(i -> {
                    if (i < 400) return "user:" + (1000 + i);
                    if (i < 700) return "session:" + String.format("%06x", i * 31337);
                    if (i < 900) return "product:" + (i - 700);
                    return "order:" + (100000 + i);
                })
                .collect(Collectors.toList());
    }
}
