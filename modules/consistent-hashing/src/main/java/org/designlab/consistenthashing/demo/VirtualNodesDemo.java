package org.designlab.consistenthashing.demo;

import org.infra.hashing.ConsistentHashRouter;
import org.infra.hashing.Md5HashFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Shows why you need virtual nodes, not just one ring position per physical node.
 *
 * <p>With 1 virtual node per physical node, key distribution is highly skewed — one
 * server might handle 70% of traffic, another 5%. Virtual nodes fix this by spreading
 * each physical node's "presence" across the ring.</p>
 *
 * <p>Run order: 5 (last — builds on all prior demos).</p>
 */
@Component
@Order(5)
public class VirtualNodesDemo implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(VirtualNodesDemo.class);

    // 3 physical nodes.
    private static final List<String> NODES = List.of("cache1:6379", "cache2:6379", "cache3:6379");

    // 5000 keys for statistically meaningful distribution measurement.
    private static final List<String> KEYS = IntStream.range(0, 5000)
            .mapToObj(i -> "key:" + i)
            .collect(Collectors.toList());

    @Override
    public void run(String... args) {
        log.info("");
        log.info("══════════════════════════════════════════════════════════");
        log.info(" DEMO 5: Virtual Nodes — Why 1 position per node is not enough");
        log.info("══════════════════════════════════════════════════════════");

        log.info("");
        log.info("3 physical nodes, {} test keys.", KEYS.size());

        // ── 1 virtual node per physical node (the naive ring) ─────────────
        runDistributionTest(1,  "1 vnode/node — raw consistent hashing");
        runDistributionTest(5,  "5 vnodes/node — getting better");
        runDistributionTest(50, "50 vnodes/node — reasonable");
        runDistributionTest(150,"150 vnodes/node — good balance (default)");

        log.info("");
        log.info("Key observations:");
        log.info("  1 vnode:   Ring has only 3 positions. Key distribution depends entirely on");
        log.info("             where MD5 hashes those 3 strings — could be wildly uneven.");
        log.info("  150 vnodes: Each node has 150 positions spread across the ring.");
        log.info("             By the law of large numbers, each node gets ~1/3 of keys.");
        log.info("");
        log.info("Tradeoff:");
        log.info("  More vnodes = better balance + more memory + slower add/remove.");
        log.info("  150 is the standard default (used by Cassandra, Riak historically).");
        log.info("  For 10-node cluster × 150 vnodes = 1,500 TreeMap entries. Negligible.");
        log.info("  For 1,000-node cluster × 150 vnodes = 150,000 entries. Still fine.");
        log.info("");
        log.info(">>> See docs/04_virtual_nodes.md for the full tradeoff analysis.");
        log.info("══════════════════════════════════════════════════════════");
    }

    private void runDistributionTest(int vnodeCount, String label) {
        ConsistentHashRouter<String> router = new ConsistentHashRouter<>(
                new Md5HashFunction(), vnodeCount, NODES
        );

        Map<String, Long> counts = new HashMap<>();
        NODES.forEach(n -> counts.put(n, 0L));
        for (String key : KEYS) {
            counts.merge(router.getNode(key), 1L, Long::sum);
        }

        long min = counts.values().stream().mapToLong(Long::longValue).min().orElse(0);
        long max = counts.values().stream().mapToLong(Long::longValue).max().orElse(0);
        double mean = KEYS.size() / (double) NODES.size();
        double stdDev = standardDeviation(new ArrayList<>(counts.values()), mean);
        double imbalance = (max - min) * 100.0 / mean;

        log.info("");
        log.info("  [{}]", label);
        counts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> {
                    double share = e.getValue() * 100.0 / KEYS.size();
                    log.info("    {}: {} keys ({}%)", e.getKey(), e.getValue(),
                            String.format("%.1f", share));
                });
        log.info("    stdDev={}  imbalance={}%",
                String.format("%.1f", stdDev),
                String.format("%.1f", imbalance));
    }

    private static double standardDeviation(List<Long> values, double mean) {
        double variance = values.stream()
                .mapToDouble(v -> (v - mean) * (v - mean))
                .average()
                .orElse(0.0);
        return Math.sqrt(variance);
    }
}
