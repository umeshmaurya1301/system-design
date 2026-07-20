package org.designlab.consistenthashing.controller;

import org.infra.hashing.ConsistentHashRouter;
import org.infra.hashing.Md5HashFunction;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * REST API for interactively exploring the consistent hash ring.
 *
 * <p>The router is initialized with 4 servers and 150 virtual nodes per server.
 * Endpoints allow you to route keys, add/remove nodes, and inspect remapping live.</p>
 *
 * <pre>
 * curl http://localhost:8081/demo/hash?key=user:1001
 * curl http://localhost:8081/demo/nodes
 * curl http://localhost:8081/demo/replicas?key=user:1001&count=3
 * curl http://localhost:8081/demo/distribution?sampleSize=1000
 * curl -X POST http://localhost:8081/demo/addNode?node=server5:6379
 * curl -X DELETE http://localhost:8081/demo/removeNode?node=server2:6379
 * </pre>
 */
@RestController
@RequestMapping("/demo")
public class HashDemoController {

    // The router is mutable state — addNode/removeNode change it.
    // HashRing uses a ReadWriteLock internally, so concurrent REST calls are safe.
    private final ConsistentHashRouter<String> router;

    // A stable sample set used to measure remapping impact across add/remove calls.
    private static final List<String> SAMPLE_KEYS = IntStream.range(0, 200)
            .mapToObj(i -> "key:" + i)
            .collect(Collectors.toList());

    public HashDemoController() {
        this.router = new ConsistentHashRouter<>(
                new Md5HashFunction(),
                150,
                List.of("server1:6379", "server2:6379", "server3:6379", "server4:6379")
        );
    }

    /**
     * Routes a key to its responsible node.
     *
     * <pre>curl "http://localhost:8081/demo/hash?key=user:1001"</pre>
     */
    @GetMapping("/hash")
    public ResponseEntity<Map<String, Object>> hash(@RequestParam String key) {
        String node = router.getNode(key);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("key", key);
        response.put("node", node);
        return ResponseEntity.ok(response);
    }

    /**
     * Lists all nodes currently in the ring.
     *
     * <pre>curl "http://localhost:8081/demo/nodes"</pre>
     */
    @GetMapping("/nodes")
    public ResponseEntity<Map<String, Object>> listNodes() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("nodes", router.getNodes());
        response.put("nodeCount", router.getNodes().size());
        response.put("virtualNodeCount", router.virtualNodeCount());
        return ResponseEntity.ok(response);
    }

    /**
     * Returns the replica list (primary + N-1 replicas) for a key.
     *
     * <pre>curl "http://localhost:8081/demo/replicas?key=user:1001&count=3"</pre>
     */
    @GetMapping("/replicas")
    public ResponseEntity<Map<String, Object>> replicas(
            @RequestParam String key,
            @RequestParam(defaultValue = "3") int count) {

        List<String> replicas = router.getReplicaNodes(key, count);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("key", key);
        response.put("primary", replicas.isEmpty() ? null : replicas.get(0));
        response.put("replicas", replicas);
        response.put("replicationFactor", count);
        return ResponseEntity.ok(response);
    }

    /**
     * Shows the key distribution across all nodes for a sample of keys.
     *
     * <pre>curl "http://localhost:8081/demo/distribution?sampleSize=1000"</pre>
     */
    @GetMapping("/distribution")
    public ResponseEntity<Map<String, Object>> distribution(
            @RequestParam(defaultValue = "200") int sampleSize) {

        List<String> keys = IntStream.range(0, Math.min(sampleSize, 10_000))
                .mapToObj(i -> "key:" + i)
                .collect(Collectors.toList());

        Map<String, Long> counts = new HashMap<>();
        router.getNodes().forEach(n -> counts.put(n, 0L));
        for (String key : keys) {
            counts.merge(router.getNode(key), 1L, Long::sum);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("totalKeys", keys.size());
        response.put("distribution", counts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        e -> Map.of(
                                "count", e.getValue(),
                                "percent", String.format("%.1f%%", e.getValue() * 100.0 / keys.size())
                        ),
                        (a, b) -> a,
                        LinkedHashMap::new
                )));
        return ResponseEntity.ok(response);
    }

    /**
     * Adds a node and reports which sample keys moved to it.
     *
     * <pre>curl -X POST "http://localhost:8081/demo/addNode?node=server5:6379"</pre>
     */
    @PostMapping("/addNode")
    public ResponseEntity<Map<String, Object>> addNode(@RequestParam String node) {
        if (router.getNodes().contains(node)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Node already exists: " + node));
        }

        // Snapshot routing before the change.
        Map<String, String> before = routeAll(SAMPLE_KEYS);

        router.addNode(node);

        // Compute which keys moved.
        Map<String, String> after = routeAll(SAMPLE_KEYS);
        List<String> movedKeys = SAMPLE_KEYS.stream()
                .filter(k -> !before.get(k).equals(after.get(k)))
                .collect(Collectors.toList());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("addedNode", node);
        response.put("totalNodes", router.getNodes().size());
        response.put("virtualNodeCount", router.virtualNodeCount());
        response.put("sampleSize", SAMPLE_KEYS.size());
        response.put("keysMoved", movedKeys.size());
        response.put("remappingPercent",
                String.format("%.1f%%", movedKeys.size() * 100.0 / SAMPLE_KEYS.size()));
        response.put("movedKeys", movedKeys);
        return ResponseEntity.ok(response);
    }

    /**
     * Removes a node and reports which sample keys moved away from it.
     *
     * <pre>curl -X DELETE "http://localhost:8081/demo/removeNode?node=server2:6379"</pre>
     */
    @DeleteMapping("/removeNode")
    public ResponseEntity<Map<String, Object>> removeNode(@RequestParam String node) {
        if (!router.getNodes().contains(node)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Node not found: " + node));
        }
        if (router.getNodes().size() <= 1) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Cannot remove the last node"));
        }

        Map<String, String> before = routeAll(SAMPLE_KEYS);

        // Count how many keys were on the node being removed.
        long keysOnRemovedNode = SAMPLE_KEYS.stream()
                .filter(k -> node.equals(before.get(k)))
                .count();

        router.removeNode(node);

        Map<String, String> after = routeAll(SAMPLE_KEYS);
        List<Map<String, String>> movedKeys = new ArrayList<>();
        for (String key : SAMPLE_KEYS) {
            if (!before.get(key).equals(after.get(key))) {
                movedKeys.add(Map.of("key", key, "from", before.get(key), "to", after.get(key)));
            }
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("removedNode", node);
        response.put("totalNodes", router.getNodes().size());
        response.put("keysOwnedByRemovedNode", keysOnRemovedNode);
        response.put("keysMoved", movedKeys.size());
        response.put("movedKeys", movedKeys);
        return ResponseEntity.ok(response);
    }

    private Map<String, String> routeAll(List<String> keys) {
        Map<String, String> result = new HashMap<>();
        for (String key : keys) {
            result.put(key, router.getNode(key));
        }
        return result;
    }
}
