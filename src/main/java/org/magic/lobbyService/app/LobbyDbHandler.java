package org.magic.lobbyService.app;

import java.time.Instant;
import java.util.List;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.magic.common.mongo.ReactiveMongo;
import org.magic.lobbyService.api.Lobby;
import org.magic.lobbyService.api.LobbyStatus;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;

import io.quarkus.mongodb.panache.reactive.ReactivePanacheMongoRepositoryBase;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * Reactive repository for lobbies. The lobby code is the document ID.
 */
@ApplicationScoped
public class LobbyDbHandler implements ReactivePanacheMongoRepositoryBase<Lobby, String> {
    private static final Logger LOGGER = LogManager.getLogger(LobbyDbHandler.class);

    public Uni<Void> insertLobby(final Lobby lobby) {
        return persist(lobby)
                .invoke(ignored -> LOGGER.info("Created lobby: {}", lobby.getLobbyCode()))
                .replaceWithVoid();
    }

    public Uni<Lobby> findByCode(final String lobbyCode) {
        return ReactiveMongo.requiredOptional(findByIdOptional(lobbyCode), () -> {
            LOGGER.warn("Unable to find lobby with code: {}", lobbyCode);
            return new IllegalStateException("Unable to find lobby with code: " + lobbyCode);
        });
    }

    public Uni<Boolean> lobbyExists(final String lobbyCode) {
        return findByIdOptional(lobbyCode).map(java.util.Optional::isPresent);
    }

    /**
     * Replaces the whole lobby document. Rejects updates that matched nothing,
     * preserving the historical "lobby must exist" contract.
     */
    public Uni<Void> updateLobby(final Lobby lobby) {
        return mongoCollection().replaceOne(new org.bson.Document("_id", lobby.getLobbyCode()), lobby)
                .map(result -> {
                    if (result.getModifiedCount() == 0 && result.getUpsertedId() == null) {
                        LOGGER.error("Unable to update lobby: {}", lobby.getLobbyCode());
                        throw new IllegalStateException("Unable to update lobby: " + lobby.getLobbyCode());
                    }
                    return result;
                })
                .replaceWithVoid();
    }

    /**
     * Updates only the matching player's heartbeat timestamp. Unlike
     * {@link #updateLobby(Lobby)}, this cannot clobber concurrent lobby
     * mutations and is safe to run while a WebSocket connection is open.
     *
     * <p>A missing player or lobby is not treated as an error: the player may
     * have left, or the lobby may have been cleaned up, between the connection
     * being registered and the heartbeat write.</p>
     *
     * @param lobbyCode   the lobby document id
     * @param playerToken the player's lobby token
     * @param timestamp   the heartbeat instant
     * @return completion
     */
    public Uni<Void> touchPlayer(final String lobbyCode, final String playerToken, final Instant timestamp) {
        return mongoCollection().updateOne(
                        Filters.eq("_id", lobbyCode),
                        Updates.set("players.$[player].lastPollAt", timestamp),
                        new UpdateOptions().arrayFilters(
                                List.of(Filters.eq("player.playerToken", playerToken))))
                .replaceWithVoid();
    }

    public Uni<Void> deleteLobby(final String lobbyCode) {
        return deleteById(lobbyCode)
                .invoke(ignored -> LOGGER.info("Deleted lobby: {}", lobbyCode))
                .replaceWithVoid();
    }

    public Uni<List<Lobby>> findLobbiesByStatus(final LobbyStatus status) {
        return list("status = ?1", status);
    }

    /**
     * Finds every lobby created before the cutoff, regardless of status. Used
     * by the hard max-lifetime cleanup.
     *
     * @param cutoff exclusive creation-time cutoff
     * @return matching lobbies
     */
    public Uni<List<Lobby>> findLobbiesCreatedBefore(final Instant cutoff) {
        return list("createdAt < ?1", cutoff);
    }
}
