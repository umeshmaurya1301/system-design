package org.designlab.grpc.client;

import io.grpc.ManagedChannel;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.designlab.grpc.proto.ChatMessage;
import org.designlab.grpc.proto.CreateUserRequest;
import org.designlab.grpc.proto.CreateUsersSummary;
import org.designlab.grpc.proto.GetUserRequest;
import org.designlab.grpc.proto.ListUsersRequest;
import org.designlab.grpc.proto.Plan;
import org.designlab.grpc.proto.User;
import org.designlab.grpc.proto.UserServiceGrpc;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Demonstrates all four gRPC calling patterns against the live server.
 *
 * <h2>Stub types</h2>
 * <p>protoc generates several stubs from the same service definition, and which one you can use
 * depends on the RPC shape:</p>
 * <ul>
 *   <li><b>blocking stub</b> — synchronous. Works for unary (returns the value) and for server
 *       streaming (returns an {@code Iterator}). Cannot do client or bidirectional streaming,
 *       because those need you to write while also reading.</li>
 *   <li><b>async stub</b> — callback based via {@code StreamObserver}. Works for all four.</li>
 *   <li><b>future stub</b> — returns {@code ListenableFuture}. Unary only.</li>
 * </ul>
 */
@Component
@Order(1)
public class FourRpcTypesDemo implements CommandLineRunner {

    private final UserServiceGrpc.UserServiceBlockingStub blockingStub;
    private final UserServiceGrpc.UserServiceStub asyncStub;

    public FourRpcTypesDemo(ManagedChannel channel) {
        // Stubs are cheap, immutable view objects over the channel. Creating one per call is fine;
        // creating a CHANNEL per call is not.
        this.blockingStub = UserServiceGrpc.newBlockingStub(channel);
        this.asyncStub = UserServiceGrpc.newStub(channel);
    }

    @Override
    public void run(String... args) throws Exception {
        header("THE FOUR gRPC RPC TYPES");
        unary();
        serverStreaming();
        clientStreaming();
        bidirectionalStreaming();
    }

    // ------------------------------------------------------------------------
    // 1. UNARY
    // ------------------------------------------------------------------------
    private void unary() {
        // ASCII only in console strings: the default Windows console codepage renders
        // an em dash as '?'.
        section("1. UNARY  ->  rpc GetUser (GetUserRequest) returns (User)",
                "REST equivalent: GET /api/users/{id}");

        User user = blockingStub.getUser(GetUserRequest.newBuilder().setId(3).build());
        System.out.println("  got: id=" + user.getId()
                + " name=" + user.getName()
                + " plan=" + user.getPlan()
                + " tags=" + user.getTagsList());

        // Error handling: a failed RPC throws, carrying a typed status code. Contrast with REST,
        // where a 404 is just another response the caller may forget to check.
        try {
            blockingStub.getUser(GetUserRequest.newBuilder().setId(9999).build());
            System.out.println("  UNEXPECTED: no error for a missing id");
        } catch (StatusRuntimeException e) {
            System.out.println("  missing id -> status=" + e.getStatus().getCode()
                    + " desc=\"" + e.getStatus().getDescription() + "\"");
        }
    }

    // ------------------------------------------------------------------------
    // 2. SERVER STREAMING
    // ------------------------------------------------------------------------
    private void serverStreaming() {
        section("2. SERVER STREAMING  ->  returns (stream User)",
                "REST equivalent: none clean. Needs SSE, or pagination with N round trips.");

        // The blocking stub hands back an Iterator. Each next() pulls the next message off the
        // open HTTP/2 stream — records arrive incrementally, not as one buffered array.
        Iterator<User> users = blockingStub.listUsers(ListUsersRequest.newBuilder()
                .setFilterPlan(Plan.PLAN_PRO)
                .setLimit(4)
                .build());

        int n = 0;
        while (users.hasNext()) {
            User user = users.next();
            n++;
            System.out.println("  streamed #" + n + ": " + user.getName() + " (" + user.getPlan() + ")");
        }
        System.out.println("  stream closed after " + n + " message(s)");
    }

    // ------------------------------------------------------------------------
    // 3. CLIENT STREAMING
    // ------------------------------------------------------------------------
    private void clientStreaming() throws InterruptedException {
        section("3. CLIENT STREAMING  ->  rpc CreateUsers (stream CreateUserRequest)",
                "REST equivalent: POST with the entire batch in one body.");

        // Async stub only — we need to write repeatedly while the response arrives later.
        // The latch exists because the call is asynchronous and run() would otherwise return
        // before the server replied.
        CountDownLatch done = new CountDownLatch(1);

        StreamObserver<CreateUserRequest> requestObserver =
                asyncStub.createUsers(new StreamObserver<>() {
                    @Override
                    public void onNext(CreateUsersSummary summary) {
                        System.out.println("  summary: created=" + summary.getCreated()
                                + " ids=" + summary.getIdsList()
                                + " requestBytesSeen=" + summary.getRequestBytesSeen());
                    }

                    @Override
                    public void onError(Throwable t) {
                        System.err.println("  upload failed: " + t.getMessage());
                        done.countDown();
                    }

                    @Override
                    public void onCompleted() {
                        done.countDown();
                    }
                });

        // Each send goes out immediately. Nothing accumulates a full batch in memory.
        for (int i = 1; i <= 3; i++) {
            requestObserver.onNext(CreateUserRequest.newBuilder()
                    .setName("streamed-user-" + i)
                    .setEmail("streamed" + i + "@designlab.example")
                    .setPlan(Plan.PLAN_ENTERPRISE)
                    .build());
            System.out.println("  sent record " + i);
        }

        // Half-close: "I am done sending." The server's onCompleted() fires now.
        requestObserver.onCompleted();
        done.await(5, TimeUnit.SECONDS);
    }

    // ------------------------------------------------------------------------
    // 4. BIDIRECTIONAL STREAMING
    // ------------------------------------------------------------------------
    private void bidirectionalStreaming() throws InterruptedException {
        section("4. BIDIRECTIONAL STREAMING  ->  rpc Chat (stream) returns (stream)",
                "REST equivalent: none. This is WebSocket territory.");

        CountDownLatch done = new CountDownLatch(1);

        StreamObserver<ChatMessage> requestObserver =
                asyncStub.chat(new StreamObserver<>() {
                    @Override
                    public void onNext(ChatMessage reply) {
                        // Replies arrive while we are still sending. The two directions are
                        // independent streams multiplexed on one connection.
                        System.out.println("  <- [" + reply.getFrom() + "] " + reply.getText());
                    }

                    @Override
                    public void onError(Throwable t) {
                        System.err.println("  chat failed: " + t.getMessage());
                        done.countDown();
                    }

                    @Override
                    public void onCompleted() {
                        done.countDown();
                    }
                });

        for (String text : new String[]{"hello", "how does multiplexing work?", "bye"}) {
            System.out.println("  -> [client] " + text);
            requestObserver.onNext(ChatMessage.newBuilder()
                    .setFrom("client")
                    .setText(text)
                    .setSentAtEpochMs(System.currentTimeMillis())
                    .build());
            // Small pause purely so the interleaving is visible in the console output.
            Thread.sleep(120);
        }

        requestObserver.onCompleted();
        done.await(5, TimeUnit.SECONDS);
    }

    // ------------------------------------------------------------------------

    private static void header(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println("  " + title);
        System.out.println("=".repeat(78));
    }

    private static void section(String title, String restNote) {
        System.out.println();
        System.out.println("-".repeat(78));
        System.out.println("  " + title);
        System.out.println("  " + restNote);
        System.out.println("-".repeat(78));
    }
}
