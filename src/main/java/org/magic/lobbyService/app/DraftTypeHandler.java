package org.magic.lobbyService.app;

import java.util.List;
import java.util.Map;

import org.magic.lobbyService.api.LobbyPlayer;

import io.smallrye.mutiny.Uni;

/**
 * Strategy for starting a game of a specific draft format from a lobby.
 * Each supported draft type provides a handler bean that knows how to translate
 * a lobby's player list and opaque config into the game service for that format.
 */
public interface DraftTypeHandler {

    /**
     * @return the draft type identifier this handler supports (e.g. "pyramid", "classic")
     */
    String draftType();

    /**
     * @return the default minimum player count for this draft type
     */
    int defaultMinPlayers();

    /**
     * @return the default maximum player count for this draft type
     */
    int defaultMaxPlayers();

    /**
     * Validates a lobby's player slots and opaque config against the actual
     * cube before the lobby is persisted.
     *
     * @param minPlayers   minimum players required to start
     * @param maxPlayers   maximum player capacity
     * @param config       the opaque lobby config for this draft type
     * @param cubeCardCount mainboard card count of the resolved cube
     * @throws LobbyValidationException when the setup is invalid for this draft type
     */
    void validateLobbyConfig(int minPlayers, int maxPlayers, Map<String, Object> config,
                             int cubeCardCount);

    /**
     * Starts a game for the given draft type. The game ID is always generated
     * by the backend and returned once the game has been created.
     *
     * @param cubeID  the cube to draft from
     * @param players the lobby players in draft-seat order
     * @param config  the opaque lobby config for this draft type
     * @return a {@link Uni} emitting the generated game ID
     */
    Uni<String> startGame(String cubeID, List<LobbyPlayer> players, Map<String, Object> config);

    /**
     * Reads an integer value from a lobby's opaque config map. JSON numbers
     * arrive as {@link Number}s of various concrete types; anything absent or
     * non-numeric falls back to the default.
     *
     * @param config       the lobby config
     * @param key          the config key
     * @param defaultValue the value to use when the key is absent or not numeric
     * @return the config value as an int
     */
    static int intConfig(final Map<String, Object> config, final String key, final int defaultValue) {
        Object value = config.get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        return defaultValue;
    }
}
