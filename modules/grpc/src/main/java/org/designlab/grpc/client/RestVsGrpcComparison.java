package org.designlab.grpc.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.grpc.ManagedChannel;
import org.designlab.grpc.proto.GetUserRequest;
import org.designlab.grpc.proto.User;
import org.designlab.grpc.proto.UserServiceGrpc;
import org.designlab.grpc.rest.UserDto;
import org.designlab.grpc.server.UserGrpcService;
import org.designlab.grpc.store.UserRecord;
import org.designlab.grpc.store.UserStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.Arrays;
import java.util.List;

import static org.designlab.grpc.rest.UserRestController.toDto;

/**
 * Measured, side-by-side comparison of the same operation over REST/JSON and over gRPC/protobuf.
 *
 * <h2>What this measures honestly</h2>
 * <p><b>Payload size</b> is a real, portable result. The same logical record serialised as JSON and
 * as protobuf differs by a fixed ratio that does not depend on this machine. Trust these numbers.</p>
 *
 * <p><b>Latency</b> here is far less meaningful than it looks, and you should say so in an interview
 * rather than quoting a number:</p>
 * <ul>
 *   <li>Both calls go over loopback, so network RTT — where gRPC's smaller payloads and header
 *       compression actually pay off — is approximately zero.</li>
 *   <li>The JVM is not warmed to steady state; a few hundred iterations is not a JMH benchmark.</li>
 *   <li>Tomcat and Netty have different threading models, so some of the delta is server
 *       architecture, not protocol.</li>
 * </ul>
 * <p>The honest claim is directional: gRPC avoids per-call connection setup and header re-sending,
 * and ships fewer bytes. On a real network with real RTT the gap widens; on loopback it is muted.</p>
 */
@Component
@Order(2)
public class RestVsGrpcComparison implements CommandLineRunner {

    private static final int WARMUP_ITERATIONS = 200;
    private static final int MEASURED_ITERATIONS = 500;
    private static final long TARGET_USER_ID = 3;

    private final UserServiceGrpc.UserServiceBlockingStub blockingStub;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final UserStore store;
    private final String restBaseUrl;

    public RestVsGrpcComparison(ManagedChannel channel,
                                RestTemplate restTemplate,
                                ObjectMapper objectMapper,
                                UserStore store,
                                @Value("${server.port}") int serverPort) {
        this.blockingStub = UserServiceGrpc.newBlockingStub(channel);
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.store = store;
        this.restBaseUrl = "http://localhost:" + serverPort;
    }

    @Override
    public void run(String... args) throws Exception {
        // ASCII only: see note in FourRpcTypesDemo about the Windows console codepage.
        header("REST/JSON  vs  gRPC/PROTOBUF  --  MEASURED");
        comparePayloadSize();
        compareLatency();
        printCaveats();
        printFeatureMatrix();
    }

    // ------------------------------------------------------------------------
    // Payload size — the portable, trustworthy result
    // ------------------------------------------------------------------------
    private void comparePayloadSize() throws Exception {
        UserRecord record = store.findById(TARGET_USER_ID).orElseThrow();

        // Exactly the bytes that go on the wire as the response body, in each format.
        UserDto dto = toDto(record);
        byte[] jsonBytes = objectMapper.writeValueAsBytes(dto);

        User proto = UserGrpcService.toProto(record);
        byte[] protoBytes = proto.toByteArray();

        section("PAYLOAD SIZE for one User record (response body only)");
        System.out.println("  JSON     : " + jsonBytes.length + " bytes");
        System.out.println("  protobuf : " + protoBytes.length + " bytes");
        System.out.printf("  protobuf is %.1f%% smaller (%.2fx)%n",
                100.0 * (jsonBytes.length - protoBytes.length) / jsonBytes.length,
                (double) jsonBytes.length / protoBytes.length);

        System.out.println();
        System.out.println("  JSON on the wire:");
        System.out.println("    " + new String(jsonBytes));
        System.out.println();
        System.out.println("  protobuf on the wire (hex):");
        System.out.println("    " + toHex(protoBytes));
        System.out.println();
        System.out.println("  Why protobuf is smaller: field NAMES are absent. \"createdAtEpochMillis\"");
        System.out.println("  costs 22 bytes in every JSON message; in protobuf it is field number 6,");
        System.out.println("  encoded in a single tag byte. Integers are varint-encoded rather than");
        System.out.println("  written as decimal digit strings. There are no quotes, colons, commas,");
        System.out.println("  or braces because the schema already tells both sides the structure.");
    }

    // ------------------------------------------------------------------------
    // Latency — directional only, caveats printed below
    // ------------------------------------------------------------------------
    private void compareLatency() {
        String url = restBaseUrl + "/api/users/" + TARGET_USER_ID;
        GetUserRequest grpcRequest = GetUserRequest.newBuilder().setId(TARGET_USER_ID).build();

        // Warm up both paths: JIT compilation, connection establishment, Jackson reflection cache.
        for (int i = 0; i < WARMUP_ITERATIONS; i++) {
            restTemplate.getForObject(url, UserDto.class);
            blockingStub.getUser(grpcRequest);
        }

        long[] restTimings = new long[MEASURED_ITERATIONS];
        long[] grpcTimings = new long[MEASURED_ITERATIONS];

        for (int i = 0; i < MEASURED_ITERATIONS; i++) {
            long t0 = System.nanoTime();
            restTemplate.getForObject(url, UserDto.class);
            restTimings[i] = System.nanoTime() - t0;

            long t1 = System.nanoTime();
            blockingStub.getUser(grpcRequest);
            grpcTimings[i] = System.nanoTime() - t1;
        }

        Arrays.sort(restTimings);
        Arrays.sort(grpcTimings);

        section("UNARY CALL LATENCY over loopback (" + MEASURED_ITERATIONS + " iterations, after "
                + WARMUP_ITERATIONS + " warmup)");
        System.out.printf("  %-10s %10s %10s %10s%n", "", "p50", "p90", "p99");
        System.out.printf("  %-10s %10s %10s %10s%n", "REST/JSON",
                micros(percentile(restTimings, 50)),
                micros(percentile(restTimings, 90)),
                micros(percentile(restTimings, 99)));
        System.out.printf("  %-10s %10s %10s %10s%n", "gRPC",
                micros(percentile(grpcTimings, 50)),
                micros(percentile(grpcTimings, 90)),
                micros(percentile(grpcTimings, 99)));
    }

    private void printCaveats() {
        section("HOW TO READ THE LATENCY NUMBERS");
        System.out.println("  Payload size above is a real result. Latency here is NOT a benchmark:");
        System.out.println("    - loopback means ~0 network RTT, which is precisely where gRPC's");
        System.out.println("      smaller payloads and HPACK header compression earn their keep;");
        System.out.println("    - a few hundred iterations is not steady-state JVM measurement;");
        System.out.println("    - Tomcat vs Netty threading differences are mixed into the delta.");
        System.out.println("  Quote the size ratio in an interview. For latency, describe the");
        System.out.println("  mechanism (no per-call handshake, multiplexed streams, no header");
        System.out.println("  re-send, binary parse) rather than a number from a laptop.");
    }

    private void printFeatureMatrix() {
        section("WHERE EACH ONE ACTUALLY WINS");
        List<String[]> rows = List.of(
                new String[]{"Contract", "OpenAPI, optional, drifts", "user.proto, compiler-enforced"},
                new String[]{"Payload", "JSON text, self-describing", "protobuf binary, schema-driven"},
                new String[]{"Transport", "usually HTTP/1.1", "HTTP/2, always"},
                new String[]{"Streaming", "unary only (SSE/WS to fake it)", "4 shapes, native"},
                new String[]{"Browser support", "native, universal", "needs grpc-web + proxy"},
                new String[]{"Human debuggable", "curl + eyes", "needs grpcurl/reflection"},
                new String[]{"Cross-language", "hand-written clients", "generated from one .proto"},
                new String[]{"Caching", "mature HTTP cache stack", "essentially none"},
                new String[]{"Errors", "HTTP status + ad-hoc body", "typed status codes"},
                new String[]{"Schema evolution", "convention + discipline", "field numbers, reserved"});

        System.out.printf("  %-18s | %-32s | %s%n", "", "REST/JSON", "gRPC");
        System.out.println("  " + "-".repeat(18) + "-+-" + "-".repeat(32) + "-+-" + "-".repeat(32));
        for (String[] row : rows) {
            System.out.printf("  %-18s | %-32s | %s%n", row[0], row[1], row[2]);
        }

        System.out.println();
        System.out.println("  Rule of thumb: gRPC for internal service-to-service, especially");
        System.out.println("  high-volume or streaming. REST for public APIs, browser clients, and");
        System.out.println("  anywhere third parties must integrate without your toolchain.");
        System.out.println();
        System.out.println("  Servers stay up. Try:  curl " + restBaseUrl + "/api/users/1");
        System.out.println("  Stop with Ctrl+C.");
    }

    // ------------------------------------------------------------------------

    private static long percentile(long[] sortedNanos, int p) {
        int index = Math.min(sortedNanos.length - 1, (int) Math.ceil(p / 100.0 * sortedNanos.length) - 1);
        return sortedNanos[Math.max(index, 0)];
    }

    private static String micros(long nanos) {
        return String.format("%.1f us", nanos / 1000.0);
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x ", b));
        }
        return sb.toString().trim();
    }

    private static void header(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println("  " + title);
        System.out.println("=".repeat(78));
    }

    private static void section(String title) {
        System.out.println();
        System.out.println("-".repeat(78));
        System.out.println("  " + title);
        System.out.println("-".repeat(78));
    }
}
