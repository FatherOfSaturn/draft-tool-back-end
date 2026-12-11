package org.magic.lobbyService.app;

/**
 * Signals that a lobby creation request is invalid for its draft type or cube.
 * The REST layer maps this to {@code 400 Bad Request}; it is distinct from
 * unexpected internal failures, which must remain {@code 500}.
 */
public class LobbyValidationException extends RuntimeException {

    public LobbyValidationException(final String message) {
        super(message);
    }
}
