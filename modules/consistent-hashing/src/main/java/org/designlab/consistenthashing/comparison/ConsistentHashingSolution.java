package org.designlab.consistenthashing.comparison;

import org.infra.hashing.ConsistentHashRouter;
import org.infra.hashing.Md5HashFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs the exact same 3→4 node scale-out scenario as {@link ModuloHashingProblem},
 * but uses consistent hashing. Compare the remapping counts side by side.
 *
 * <p>Expected result: approximately 1/N of keys move (1/4 = 25%) instead of 75%.</p>
 *
 * <p>Run order: 3 (immediately after ModuloHashingProblem so the contrast is clear).</p>
 */
@Component
@Order(3)
public class ConsistentHashingSolution implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(ConsistentHashingSolution.class);

    private static final List<String> KEYS = ModuloHashingProblem.buildKeys();

    // 150 virtual nodes per physical node: good distribution, negligible memory.
    // See docs/04_virtual_nodes.md for how to choose this number.
    private static final int VNODES = 150;

    @Override
    public void run(String... args) {
        log.info("");
        log.info("══════════════════════════════════════════════════════════");
        log.info(" SOLUTION: Consistent Hashing — same scale-out, far less churn");
        log.info("══════════════════════════════════════════════════════════");

        // ── 3-node ring ──────────────────────────────────────────────────
        ConsistentHashRouter<String> router = new ConsistentHashRouter<>(
                new Md5HashFunction(), VNODES,
                List.of("server1:6379", "server2:6379", "server3:6379")
        );

        Map<String, String> routingBefore = routeAll(KEYS, router);
        log.info("Step 1: 3-node ring. Virtual nodes on ring: {}", router.virtualNodeCount());
        printDistribution(routingBefore, "Before (3 nodes)");

        // ── Add 1 node (same as ModuloHashingProblem Step 2) ────────────
        router.addNode("server4:6379");
        Map<String, String> routingAfter = routeAll(KEYS, router);

        // ── Count moved keys ─────────────────────────────────────────────
        long moved = KEYS.stream()
                .filter(k -> !routingBefore.get(k).equals(routingAfter.get(k)))
                .count();
        double pct = moved * 100.0 / KEYS.size();

        log.info("Step 2: Added server4:6379 (now 4 nodes).");
        printDistribution(routingAfter, "After (4 nodes)");
        log.info("Result: {}/{} keys remapped ({}%)", moved, KEYS.size(), String.format("%.1f", pct));
        log.info("");
        log.info(">>> Only the keys in server4's ring segment moved.");
        log.info(">>> The other ~75% of keys are UNDISTURBED.");
        log.info(">>> Those cache entries remain warm — no stampede.");
        log.info("");

        // ── The math ─────────────────────────────────────────────────────
        // When adding the Nth node, it claims roughly 1/N of the ring.
        // Only the keys in that 1/N segment need to move.
        // With 4 nodes: ~1/4 = ~25% should move. Actual varies by vnode placement.
        log.info("Why ~{}%?", Math.round(100.0 / 4));
        log.info("  The new node claims ~1/N = 1/4 of the ring.");
        log.info("  Only keys in that segment need remapping.");
        log.info("  More virtual nodes → closer to the theoretical minimum.");
        log.info("");

        // ── Side-by-side comparison ───────────────────────────────────────
        log.info("┌────────────────────────────────────────────────────────┐");
        log.info("│  Comparison: 3→4 nodes, 1000 keys                     │");
        log.info("├────────────────────────────────────────────────────────┤");
        log.info("│  Modulo hashing:      ~750/1000 keys moved  (~75%)    │");
        log.info("│  Consistent hashing:  ~{}/1000 keys moved  (~{}%)    │",
                moved, String.format("%.0f", pct));
        log.info("└────────────────────────────────────────────────────────┘");
        log.info("══════════════════════════════════════════════════════════");
    }

    private static Map<String, String> routeAll(List<String> keys, ConsistentHashRouter<String> router) {
        Map<String, String> result = new HashMap<>();
        for (String key : keys) {
            result.put(key, router.getNode(key));
        }
        return result;
    }

    private void printDistribution(Map<String, String> routing, String label) {
        Map<String, Long> counts = new HashMap<>();
        routing.values().forEach(n -> counts.merge(n, 1L, Long::sum));
        log.info("  {} distribution:", label);
        counts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> log.info("    {}: {} keys", e.getKey(), e.getValue()));
    }
}
