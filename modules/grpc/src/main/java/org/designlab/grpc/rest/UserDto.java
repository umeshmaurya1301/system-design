package org.designlab.grpc.rest;

import java.util.List;

/**
 * JSON representation of a user — the REST side of the comparison.
 *
 * <p>Field names here are the wire contract. Rename {@code name} to {@code fullName} and every
 * client breaks, because in JSON the key string <em>is</em> the identity. Contrast with
 * {@code user.proto}, where identity is the field number and names are free to change.</p>
 */
public record UserDto(
        long id,
        String name,
        String email,
        String plan,
        List<String> tags,
        long createdAtEpochMillis
) {
}
