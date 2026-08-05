package org.designlab.grpc.rest;

import org.designlab.grpc.store.PlanTier;
import org.designlab.grpc.store.UserRecord;
import org.designlab.grpc.store.UserStore;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The REST/JSON control group.
 *
 * <p>Each endpoint is the closest honest equivalent of an RPC in {@code user.proto}:</p>
 * <table>
 *   <tr><th>gRPC</th><th>REST here</th><th>Comment</th></tr>
 *   <tr><td>GetUser (unary)</td><td>GET /api/users/{id}</td><td>Clean 1:1 match</td></tr>
 *   <tr><td>ListUsers (server stream)</td><td>GET /api/users</td>
 *       <td>Not equivalent: the whole list is buffered and sent as one body</td></tr>
 *   <tr><td>CreateUsers (client stream)</td><td>POST /api/users/bulk</td>
 *       <td>Not equivalent: the whole batch must be materialised before the call</td></tr>
 *   <tr><td>Chat (bidirectional)</td><td>&mdash;</td>
 *       <td>No REST equivalent exists. That is the point.</td></tr>
 * </table>
 */
@RestController
@RequestMapping("/api/users")
public class UserRestController {

    private final UserStore store;

    public UserRestController(UserStore store) {
        this.store = store;
    }

    /** Unary twin of {@code UserService.GetUser}. */
    @GetMapping("/{id}")
    public ResponseEntity<UserDto> getUser(@PathVariable long id) {
        // Note the failure mode: "not found" is expressed as an HTTP status the client must
        // remember to check. gRPC expresses it as Status.NOT_FOUND, which surfaces as a thrown
        // StatusRuntimeException — hard to ignore by accident.
        return store.findById(id)
                .map(UserRestController::toDto)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * Server-streaming twin of {@code UserService.ListUsers} — except it cannot stream.
     *
     * <p>The full result list is built in memory and serialised as one JSON array. The client
     * receives nothing until the last record is ready. With gRPC server streaming, the client is
     * already processing record 1 while the server is still producing record N.</p>
     */
    @GetMapping
    public List<UserDto> listUsers(@RequestParam(required = false) String plan,
                                   @RequestParam(defaultValue = "0") int limit) {
        PlanTier filter = (plan == null || plan.isBlank()) ? null : PlanTier.valueOf(plan.toUpperCase());
        return store.find(filter, limit).stream()
                .map(UserRestController::toDto)
                .toList();
    }

    /**
     * Client-streaming twin of {@code UserService.CreateUsers} — except it cannot stream either.
     *
     * <p>The entire batch arrives as one request body. A 100k-record import means a 100k-record
     * array in memory on both sides, or hand-rolled chunking with your own resume logic.</p>
     */
    @PostMapping("/bulk")
    public BulkCreateSummaryDto bulkCreate(@RequestBody List<CreateUserDto> requests) {
        List<Long> ids = requests.stream()
                .map(req -> store.create(
                        req.name(),
                        req.email(),
                        PlanTier.valueOf(req.plan().toUpperCase()),
                        List.of("source:rest")).id())
                .toList();

        // Approximate the bytes the server had to read, for symmetry with the gRPC summary.
        long bytesSeen = requests.stream()
                .mapToLong(r -> r.name().length() + r.email().length() + r.plan().length())
                .sum();

        return new BulkCreateSummaryDto(ids.size(), ids, bytesSeen);
    }

    /** Public so the comparison runner can build the exact DTO the REST endpoint would return. */
    public static UserDto toDto(UserRecord record) {
        return new UserDto(
                record.id(),
                record.name(),
                record.email(),
                record.plan().name(),
                record.tags(),
                record.createdAtEpochMillis());
    }
}
