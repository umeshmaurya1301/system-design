package org.designlab.grpc.rest;

import java.util.List;

/** Response of {@code POST /api/users/bulk} — the REST twin of {@code CreateUsersSummary}. */
public record BulkCreateSummaryDto(int created, List<Long> ids, long requestBytesSeen) {
}
