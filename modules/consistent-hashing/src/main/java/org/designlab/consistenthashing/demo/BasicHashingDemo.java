package org.designlab.consistenthashing.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Sets up the intuition: what hashing is, why we need it for routing,
 * and why the simple approach breaks.
 *
 * <p>This demo contains NO infra-hashing code — it's pure concept setup.
 * Run this first, then look at ModuloHashingProblem for the quantified failure.</p>
 *
 * <p>Run order: 1</p>
 */
@Component
@Order(1)
public class BasicHashingDemo implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(BasicHashingDemo.class);

    // A small, human-readable key set to trace manually.
    private static final List<String> SAMPLE_KEYS = List.of(
            "user:alice", "user:bob", "user:carol",
            "session:abc123", "session:def456",
            "product:iphone", "product:macbook"
    );

    @Override
    public void run(String... args) {
        log.info("");
        log.info("══════════════════════════════════════════════════════════");
        log.info(" DEMO 1: Basic Hashing — Concept Walkthrough");
        log.info("══════════════════════════════════════════════════════════");

        log.info("");
        log.info("Problem: You have 3 cache servers. A request for 'user:alice' arrives.");
        log.info("Which server handles it? You need a deterministic, stateless answer.");
        log.info("Stateless = no central coordinator needed. Deterministic = same key → same server.");
        log.info("");

        // ── Naive approach: modulo ────────────────────────────────────────
        log.info("Naive answer: hash(key) % N");
        log.info("(N = number of servers)");
        log.info("");

        int n = 3;
        log.info("With N={} servers:", n);
        for (String key : SAMPLE_KEYS) {
            int node = Math.abs(key.hashCode()) % n;
            log.info("  '{}' → hash={} → node{}",
                    key, Math.abs(key.hashCode()), node);
        }

        log.info("");
        log.info("This works perfectly... until N changes.");
        log.info("");

        // ── Show what happens when N changes ──────────────────────────────
        log.info("Now N=4 (we added a server). Same keys, new routing:");
        int nNew = 4;
        int moved = 0;
        for (String key : SAMPLE_KEYS) {
            int oldNode = Math.abs(key.hashCode()) % n;
            int newNode = Math.abs(key.hashCode()) % nNew;
            boolean remapped = oldNode != newNode;
            if (remapped) moved++;
            log.info("  '{}' → was node{}, now node{}  {}",
                    key, oldNode, newNode, remapped ? "<-- MOVED" : "");
        }
        log.info("");
        log.info("{}/{} keys moved after adding 1 server.", moved, SAMPLE_KEYS.size());
        log.info("Those are cache misses. Hits turn into DB reads. At scale, this is a stampede.");
        log.info("");

        // ── Introduce the ring idea ───────────────────────────────────────
        log.info("The fix: instead of N servers in a list, imagine a ring of 2^64 positions.");
        log.info("");
        log.info("  Hash ring (simplified, 0 to 360 degrees for visualization):");
        log.info("");
        log.info("                   0 (360)");
        log.info("              /            \\");
        log.info("    [server3:270]           [server1:90]");
        log.info("              \\            /");
        log.info("               [server2:180]");
        log.info("");
        log.info("  Key routing: hash(key) → position on ring → walk clockwise → first server.");
        log.info("  'user:alice' hashes to 150 → walk clockwise → hits server2 at 180.");
        log.info("");
        log.info("When server4 joins at position 45:");
        log.info("  Only keys between position 0 and 45 move to server4.");
        log.info("  ALL other keys are unaffected.");
        log.info("  ~25% moves instead of ~75%.");
        log.info("");
        log.info(">>> See ConsistentHashingDemo for the ring in action with real code.");
        log.info(">>> See ModuloHashingProblem for the exact numbers at 1000 keys.");
        log.info("══════════════════════════════════════════════════════════");
    }
}
