package org.magic.lobbyService.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.bson.codecs.pojo.annotations.BsonId;
import org.bson.codecs.pojo.annotations.BsonProperty;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import io.quarkus.mongodb.panache.common.MongoEntity;

/**
 * A format-agnostic lobby session that stores game configuration as opaque
 * key-value pairs. Manages the player lifecycle and delegates final game
 * creation to the existing game service.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@JsonPropertyOrder({ "lobbyCode", "draftType", "config", "hostAccountID", "creatorDisplayName", "players",
                     "minPlayers", "maxPlayers", "gameID", "privateLobby", "status", "createdAt",
                     "hostAloneSince" })
@MongoEntity(collection = "Lobbies")
public class Lobby {

    @BsonId
    @JsonProperty("lobbyCode")
    private String lobbyCode;

    @BsonProperty("draftType")
    @JsonProperty("draftType")
    private String draftType;

    @BsonProperty("config")
    @JsonProperty("config")
    private Map<String, Object> config;

    @BsonProperty("hostAccountID")
    @JsonProperty("hostAccountID")
    private String hostAccountID;

    @BsonProperty("players")
    @JsonProperty("players")
    private List<LobbyPlayer> players;

    @BsonProperty("minPlayers")
    @JsonProperty("minPlayers")
    private int minPlayers;

    @BsonProperty("maxPlayers")
    @JsonProperty("maxPlayers")
    private int maxPlayers;

    @BsonProperty("gameID")
    @JsonProperty("gameID")
    private String gameID;

    @BsonProperty("status")
    @JsonProperty("status")
    private LobbyStatus status;

    @BsonProperty("createdAt")
    @JsonProperty("createdAt")
    private Instant createdAt;

    @BsonProperty("hostAloneSince")
    @JsonProperty("hostAloneSince")
    private Instant hostAloneSince;

    @BsonProperty("creatorDisplayName")
    @JsonProperty("creatorDisplayName")
    private String creatorDisplayName;

    @BsonProperty("privateLobby")
    @JsonProperty("privateLobby")
    private boolean privateLobby;

    @BsonProperty("passkeyHash")
    @JsonIgnore
    private String passkeyHash;

    @BsonProperty("passkeySalt")
    @JsonIgnore
    private String passkeySalt;

    /**
     * Backwards-compatible constructor used by older persisted documents and
     * tests. New lobbies should use the Lombok-generated all-args constructor so
     * creator and private-lobby metadata are explicit.
     */
    public Lobby(final String lobbyCode, final String draftType, final Map<String, Object> config,
                 final String hostAccountID, final List<LobbyPlayer> players, final int minPlayers,
                 final int maxPlayers, final String gameID, final LobbyStatus status,
                 final Instant createdAt, final Instant hostAloneSince) {
        this(lobbyCode, draftType, config, hostAccountID, players, minPlayers, maxPlayers, gameID,
                status, createdAt, hostAloneSince, fallbackCreatorName(players), false, null, null);
    }

    private static String fallbackCreatorName(final List<LobbyPlayer> players) {
        if (players == null || players.isEmpty()) {
            return "Anonymous Player";
        }
        String name = players.get(0).getDisplayName();
        return name == null || name.isBlank() ? "Anonymous Player" : name;
    }
}
