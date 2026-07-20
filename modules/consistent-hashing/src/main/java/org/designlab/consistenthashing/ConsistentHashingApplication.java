package org.designlab.consistenthashing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Entry point for the consistent-hashing study module.
 *
 * <p>On startup, the following CommandLineRunners execute in order:</p>
 * <ol>
 *   <li>{@code BasicHashingDemo} — intuition: what hashing is and why modulo breaks</li>
 *   <li>{@code ModuloHashingProblem} — quantifies the modulo remapping disaster</li>
 *   <li>{@code ConsistentHashingSolution} — same scenario, shows 1/N remapping</li>
 *   <li>{@code ConsistentHashingDemo} — interactive ring walkthrough with real keys</li>
 *   <li>{@code VirtualNodesDemo} — distribution comparison: 1 vnode vs 150 vnodes</li>
 * </ol>
 *
 * <p>After all runners finish, the embedded Tomcat stays up for REST testing:</p>
 * <pre>
 *   GET  http://localhost:8081/demo/hash?key=user:1001
 *   GET  http://localhost:8081/demo/nodes
 *   POST http://localhost:8081/demo/addNode?node=server5:6379
 *   DELETE http://localhost:8081/demo/removeNode?node=server2:6379
 *   GET  http://localhost:8081/demo/replicas?key=user:1001&amp;count=3
 *   GET  http://localhost:8081/demo/distribution?sampleSize=1000
 * </pre>
 */
@SpringBootApplication
public class ConsistentHashingApplication {

    public static void main(String[] args) {
        SpringApplication.run(ConsistentHashingApplication.class, args);
    }
}
