package org.designlab.grpc.rest;

/** Request body for {@code POST /api/users/bulk} — the REST twin of {@code CreateUserRequest}. */
public record CreateUserDto(String name, String email, String plan) {
}
