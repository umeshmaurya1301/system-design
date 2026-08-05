package org.designlab.grpc.store;

import java.util.List;

/**
 * Transport-neutral user record — the single source of truth both protocols read from.
 *
 * <p>Neither the REST controller nor the gRPC service owns this type. Each maps it into its own
 * representation ({@code UserDto} → JSON, {@code proto.User} → protobuf) at the edge. That is what
 * makes the benchmark in {@code RestVsGrpcComparison} a fair comparison rather than a rigged one.</p>
 */
public record UserRecord(
        long id,
        String name,
        String email,
        PlanTier plan,
        List<String> tags,
        long createdAtEpochMillis
) {
}
