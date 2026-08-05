package org.designlab.grpc.store;

/**
 * Domain-level plan tier.
 *
 * <p>Deliberately NOT the generated {@code org.designlab.grpc.proto.Plan} enum. The store is
 * transport-neutral: if the domain model were the protobuf type, the gRPC path would get a free
 * head start in the benchmark (zero conversion work) while the REST path paid for a mapping step.
 * Keeping a plain domain enum makes both sides do the same amount of translation.</p>
 */
public enum PlanTier {
    FREE,
    PRO,
    ENTERPRISE
}
