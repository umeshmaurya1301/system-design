package org.designlab.consistenthashing.demo;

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
 * Walks through a real consistent hash ring: initial routing, node add, node remove.
 * Shows which keys move and how many — confirming the ~1/N property.
 *
 * <p>Run order: 4 (after the comparison pair, for full contrast).</p>
 */
@Component
@Order(4)
public class ConsistentHashingDemo implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(ConsistentHashingDemo.class);

    private static final List<String> KEYS = List.of(
            "user:1001", "user:1002", "user:1003", "user:1004", "user:1005",
            "session:aabbcc", "session:ddeeff", "session:112233",
            "product:42", "product:99", "product:200", "product:777",
            "order:50001", "order:50002", "order:50003",
            "payment:xyz", "payment:abc", "payment:def",
            "cart:u1001", "cart:u1002"
    );

    @Override
    public void run(String... args) {
        log.info("");
        log.info("══════════════════════════════════════════════════════════");
        log.info(" DEMO 4: Consistent Hashing — Ring Walkthrough");
        log.info("══════════════════════════════════════════════════════════");

        // ── Build the ring ────────────────────────────────────────────────
        // 150 virtual nodes per physical node. Each add() inserts 150 positions.
        // The ring is a TreeMap<Long, VirtualNode<String>> internally.
        ConsistentHashRouter<String> router = new ConsistentHashRouter<>(
                new Md5HashFunction(), 150,
                List.of("server1:6379", "server2:6379", "server3:6379")
        );

        log.info("");
        log.info("Initial ring: {} physical nodes, {} virtual nodes",
                router.getNodes().size(), router.virtualNodeCount());

        // ── Route all keys ────────────────────────────────────────────────
        Map<String, String> before = routeAll(KEYS, router);
        log.info("");
        log.info("Key routing (3-node ring):");
        before.forEach((k, v) -> log.info("  {} → {}", k, v));

        // ── Add a node ────────────────────────────────────────────────────
        log.info("");
        log.info("Adding server4:6379...");
        router.addNode("server4:6379");
        Map<String, String> afterAdd = routeAll(KEYS, router);

        List<String> movedOnAdd = KEYS.stream()
                .filter(k -> !before.get(k).equals(afterAdd.get(k)))
                .toList();

        log.info("Keys that moved to server4:");
        movedOnAdd.forEach(k ->
                log.info("  {} : {} → {}", k, before.get(k), afterAdd.get(k)));
        log.info("{}/{} keys moved ({}%)", movedOnAdd.size(), KEYS.size(),
                String.format("%.0f", movedOnAdd.size() * 100.0 / KEYS.size()));

        // ── Remove a node ─────────────────────────────────────────────────
        log.info("");
        log.info("Removing server2:6379 (simulating failure or decommission)...");
        router.removeNode("server2:6379");
        Map<String, String> afterRemove = routeAll(KEYS, router);

        List<String> movedOnRemove = KEYS.stream()
                .filter(k -> !afterAdd.get(k).equals(afterRemove.get(k)))
                .toList();

        log.info("Keys that moved away from server2:");
        movedOnRemove.forEach(k ->
                log.info("  {} : was on {}, now on {}", k, afterAdd.get(k), afterRemove.get(k)));
        log.info("{}/{} keys moved ({}%)", movedOnRemove.size(), KEYS.size(),
                String.format("%.0f", movedOnRemove.size() * 100.0 / KEYS.size()));

        // ── Replica list ──────────────────────────────────────────────────
        log.info("");
        log.info("Replica list for 'user:1001' (replication factor=2):");
        List<String> replicas = router.getReplicaNodes("user:1001", 2);
        for (int i = 0; i < replicas.size(); i++) {
            log.info("  [{}] {} {}", i, replicas.get(i), i == 0 ? "(primary)" : "(replica)");
        }

        log.info("");
        log.info(">>> HashDemoController exposes these operations as REST endpoints.");
        log.info(">>> Try: curl http://localhost:8081/demo/hash?key=user:1001");
        log.info("══════════════════════════════════════════════════════════");
    }

    private static Map<String, String> routeAll(List<String> keys, ConsistentHashRouter<String> router) {
        Map<String, String> result = new HashMap<>();
        for (String key : keys) {
            result.put(key, router.getNode(key));
        }
        return result;
    }
}
