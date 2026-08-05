package org.designlab.grpc.server;

import io.grpc.Server;
import io.grpc.ServerBuilder;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Starts and stops the gRPC server alongside the Spring context.
 *
 * <p>This is intentionally hand-rolled rather than delegating to a Spring gRPC starter. The whole
 * point of the module is to see the machinery: a gRPC server is a separate listener on its own
 * port, speaking HTTP/2, entirely independent of the embedded Tomcat that serves the REST twin.
 * Both are running in this one JVM, on different ports.</p>
 *
 * <p>{@code @PostConstruct} runs during context refresh, which completes before any
 * {@code CommandLineRunner} fires — so the demo runners can rely on the server being up.</p>
 */
@Component
public class GrpcServerLifecycle {

    private final UserGrpcService userGrpcService;
    private final int port;

    private Server server;

    public GrpcServerLifecycle(UserGrpcService userGrpcService,
                               @Value("${grpc.server.port}") int port) {
        this.userGrpcService = userGrpcService;
        this.port = port;
    }

    @PostConstruct
    public void start() throws IOException {
        server = ServerBuilder.forPort(port)
                .addService(userGrpcService)
                .build()
                .start();
        System.out.printf("  [grpc]  server listening on port %d (HTTP/2, plaintext)%n", port);
    }

    @PreDestroy
    public void stop() throws InterruptedException {
        if (server != null) {
            // shutdown() refuses new calls but lets in-flight ones finish — the graceful path.
            server.shutdown().awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
