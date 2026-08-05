package org.designlab.grpc;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestTemplate;

/**
 * Entry point for the gRPC vs REST study module.
 *
 * <p>One JVM, two servers:</p>
 * <ul>
 *   <li><b>Tomcat on 8082</b> — REST/JSON over HTTP/1.1 ({@code UserRestController})</li>
 *   <li><b>gRPC on 9090</b> — protobuf over HTTP/2 ({@code UserGrpcService})</li>
 * </ul>
 *
 * <p>Both read the same {@code UserStore}, so any difference you measure is attributable to the
 * protocol and serialisation format, not to different data or different business logic.</p>
 *
 * <p>On startup two runners execute in order:</p>
 * <ol>
 *   <li>{@code FourRpcTypesDemo} — unary, server streaming, client streaming, bidirectional</li>
 *   <li>{@code RestVsGrpcComparison} — measured payload sizes and call latency, side by side</li>
 * </ol>
 *
 * <p>After they finish, both servers stay up so you can poke at them by hand:</p>
 * <pre>
 *   curl http://localhost:8082/api/users/1
 *   curl "http://localhost:8082/api/users?plan=PRO&amp;limit=5"
 * </pre>
 */
@SpringBootApplication
public class GrpcVsRestApplication {

    public static void main(String[] args) {
        SpringApplication.run(GrpcVsRestApplication.class, args);
    }

    /**
     * A {@link ManagedChannel} is the gRPC equivalent of a connection pool, not of a socket.
     *
     * <p>It is expensive to create, cheap to share, thread-safe, and meant to live for the whole
     * application lifetime — you create one per target service, not one per call. It handles
     * name resolution, load balancing, reconnection with backoff, and HTTP/2 multiplexing
     * underneath. Creating a channel per request is the single most common gRPC performance bug.</p>
     *
     * <p>{@code usePlaintext()} disables TLS. Fine for a localhost study module; never do this
     * across a real network.</p>
     */
    @Bean(destroyMethod = "shutdownNow")
    public ManagedChannel grpcChannel(@Value("${grpc.server.port}") int port) {
        return ManagedChannelBuilder.forAddress("localhost", port)
                .usePlaintext()
                .build();
    }

    /** Plain HTTP client used by the comparison runner to call the REST twin. */
    @Bean
    public RestTemplate restTemplate() {
        return new RestTemplate();
    }
}
