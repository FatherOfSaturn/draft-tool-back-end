package org.magic.lobbyService.app;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.magic.common.cube.CubeInfoService;
import org.magic.common.util.GuestIdentity;
import org.magic.lobbyService.api.CreateLobbyRequest;
import org.magic.lobbyService.api.JoinLobbyRequest;
import org.magic.lobbyService.api.JoinLobbyResponse;
import org.magic.lobbyService.api.KickPlayerRequest;
import org.magic.lobbyService.api.LeaveLobbyRequest;
import org.magic.lobbyService.api.Lobby;
import org.magic.lobbyService.api.LobbyPlayer;
import org.magic.lobbyService.api.LobbyStatus;
import org.magic.lobbyService.api.LobbySummary;
import org.magic.lobbyService.api.StartGameRequest;
import org.magic.lobbyService.ws.LobbyDirectoryHub;
import org.magic.lobbyService.ws.LobbyEventHub;

import io.quarkus.scheduler.Scheduled;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;

/**
 * Service layer for lobby management. Handles creation, joining, leaving,
 * polling, game starting, and periodic heartbeat cleanup of stale lobbies.
 */
@ApplicationScoped
public class LobbyService {
    private static final Logger LOGGER = LogManager.getLogger(LobbyService.class);

    private static final String CODE_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final int CODE_LENGTH = 8;
    private static final int MAX_CODE_ATTEMPTS = 10;
    private static final java.util.regex.Pattern CUBE_ID_PATTERN =
            java.util.regex.Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String ANONYMOUS_PLAYER = "Anonymous Player";

    // User errors are reported inline so callers (and the access log) can tell
    // *why* a request was refused instead of only seeing a bare 400/403.
    private static final String CUBE_ID_REQUIRED = "cubeID is required in lobby config";
    private static final String CUBE_ID_INVALID = "cubeID in lobby config is invalid";
    private static final String PRIVATE_PASSKEY_REQUIRED = "passkey is required for a private lobby";
    private static final String INVALID_PASSKEY = "Invalid passkey for private lobby";
    private static final String ALREADY_IN_LOBBY = "Already in lobby";
    private static final String NAME_TAKEN = "That name is already taken in this lobby";
    private static final String LOBBY_FULL = "Lobby is full";

    private final LobbyDbHandler dbHandler;
    private final Instance<DraftTypeHandler> draftTypeHandlers;
    private final LobbyEventHub eventHub;
    private final LobbyDirectoryHub directoryHub;
    private final LobbyCleanupSettings cleanupSettings;
    private final CubeInfoService cubeInfoService;

    @Inject
    public LobbyService(final LobbyDbHandler dbHandler, final Instance<DraftTypeHandler> draftTypeHandlers,
                        final LobbyEventHub eventHub, final LobbyDirectoryHub directoryHub,
                        final LobbyCleanupSettings cleanupSettings, final CubeInfoService cubeInfoService) {
        this.dbHandler = dbHandler;
        this.draftTypeHandlers = draftTypeHandlers;
        this.eventHub = eventHub;
        this.directoryHub = directoryHub;
        this.cleanupSettings = cleanupSettings;
        this.cubeInfoService = cubeInfoService;
    }

    /**
     * Creates a new lobby, generates a unique 8-character code, and adds the host
     * as the first player. The host's lobby token is returned to the creator so it
     * can be used for polling, kicking, and starting the game.
     *
     * @param request the creation payload
     * @return the created {@link Lobby} plus the host's token
     */
    public Uni<JoinLobbyResponse> createLobby(final CreateLobbyRequest request) {
        final DraftTypeHandler handler;
        final int minPlayers;
        final int maxPlayers;
        final String cubeID;
        final PasskeyHasher.HashedPasskey hashedPasskey;
        try {
            handler = findHandler(request.draftType());
            minPlayers = request.minPlayers() != null ? request.minPlayers() : handler.defaultMinPlayers();
            maxPlayers = request.maxPlayers() != null ? request.maxPlayers() : handler.defaultMaxPlayers();
            validatePlayerBounds(handler, minPlayers, maxPlayers);
            cubeID = requireCubeID(request.config());
            if (request.privateLobby()) {
                String passkey = trimToNull(request.passkey());
                if (passkey == null) {
                    throw new LobbyValidationException(PRIVATE_PASSKEY_REQUIRED);
                }
                hashedPasskey = PasskeyHasher.hash(passkey);
            } else {
                hashedPasskey = null;
            }
        } catch (LobbyValidationException e) {
            return Uni.createFrom().failure(e);
        } catch (IllegalStateException e) {
            return Uni.createFrom().failure(new LobbyValidationException(e.getMessage()));
        }

        final String playerToken = UUID.randomUUID().toString();
        final Instant now = Instant.now();
        final String suppliedHostAccountID = trimToNull(request.hostAccountID());
        final String hostAccountID = suppliedHostAccountID != null
                ? suppliedHostAccountID
                : GuestIdentity.id(playerToken);
        final String hostDisplayName = defaultDisplayName(request.hostDisplayName());

        return cubeInfoService.getCubeInfo(cubeID)
                .onFailure(NotFoundException.class)
                .transform(t -> new LobbyValidationException(t.getMessage()))
                .chain(cubeInfo -> {
                    try {
                        handler.validateLobbyConfig(minPlayers, maxPlayers, request.config(),
                                cubeInfo.cardCount());
                    } catch (LobbyValidationException e) {
                        return Uni.createFrom().failure(e);
                    }

                    Map<String, Object> config = new LinkedHashMap<>(request.config());
                    String suppliedCubeName = trimToNull(stringValue(config.get("cubeName")));
                    config.put("cubeName", suppliedCubeName != null ? suppliedCubeName : cubeInfo.cubeName());

                    return generateUniqueCode(0)
                            .map(code -> {
                                LobbyPlayer host = new LobbyPlayer(
                                        suppliedHostAccountID,
                                        hostDisplayName,
                                        0,
                                        playerToken,
                                        now
                                );

                                return new Lobby(
                                        code,
                                        request.draftType(),
                                        config,
                                        hostAccountID,
                                        new ArrayList<>(List.of(host)),
                                        minPlayers,
                                        maxPlayers,
                                        null,
                                        LobbyStatus.WAITING,
                                        now,
                                        now,
                                        hostDisplayName,
                                        request.privateLobby(),
                                        hashedPasskey == null ? null : hashedPasskey.hash(),
                                        hashedPasskey == null ? null : hashedPasskey.salt()
                                );
                            })
                            .chain(lobby -> dbHandler.insertLobby(lobby)
                                    .invoke(ignored -> {
                                        LOGGER.info("Created lobby {} for draft type {} (private={})",
                                                lobby.getLobbyCode(), request.draftType(), lobby.isPrivateLobby());
                                        broadcastLobbyUpdated(lobby);
                                    })
                                    .replaceWith(new JoinLobbyResponse(lobby, playerToken)));
                });
    }

    private static void validatePlayerBounds(final DraftTypeHandler handler, final int minPlayers,
                                             final int maxPlayers) {
        if (minPlayers > maxPlayers) {
            throw new LobbyValidationException("minPlayers must be less than or equal to maxPlayers");
        }
        if (minPlayers < handler.defaultMinPlayers() || maxPlayers > handler.defaultMaxPlayers()) {
            throw new LobbyValidationException(handler.draftType() + " draft supports between "
                    + handler.defaultMinPlayers() + " and " + handler.defaultMaxPlayers()
                    + " player slots");
        }
    }

    private static String requireCubeID(final Map<String, Object> config) {
        String cubeID = trimToNull(stringValue(config.get("cubeID")));
        if (cubeID == null) {
            throw new LobbyValidationException(CUBE_ID_REQUIRED);
        }
        if (!CUBE_ID_PATTERN.matcher(cubeID).matches()) {
            throw new LobbyValidationException(CUBE_ID_INVALID);
        }
        return cubeID;
    }

    private static String stringValue(final Object value) {
        return value instanceof String text ? text : null;
    }

    /**
     * Adds a player to an existing waiting lobby. Generates a unique player token
     * used for subsequent poll and leave operations. Rejects duplicate accounts,
     * duplicate display names (trimmed, case-insensitive), blank names, and full lobbies.
     *
     * @param lobbyCode the lobby to join
     * @param request   the join payload
     * @return the updated lobby and the player's token
     */
    public Uni<JoinLobbyResponse> joinLobby(final String lobbyCode, final JoinLobbyRequest request) {
        return dbHandler.findByCode(lobbyCode)
                .chain(lobby -> {
                    String displayName = request.displayName().trim();
                    if (displayName.isEmpty()) {
                        throw new IllegalStateException("displayName cannot be blank");
                    }

                    if (lobby.getStatus() != LobbyStatus.WAITING) {
                        throw new IllegalStateException("Lobby " + lobbyCode + " is no longer accepting players");
                    }

                    if (lobby.isPrivateLobby() && !PasskeyHasher.matches(
                            request.passkey(), lobby.getPasskeySalt(), lobby.getPasskeyHash())) {
                        throw new SecurityException(INVALID_PASSKEY);
                    }

                    if (request.accountID() != null) {
                        boolean alreadyJoined = lobby.getPlayers().stream()
                                .anyMatch(p -> request.accountID().equals(p.getAccountID()));
                        if (alreadyJoined) {
                            throw new IllegalStateException(ALREADY_IN_LOBBY);
                        }
                    }

                    boolean nameTaken = lobby.getPlayers().stream()
                            .map(LobbyPlayer::getDisplayName)
                            .filter(Objects::nonNull)
                            .anyMatch(existing -> displayName.equalsIgnoreCase(existing.trim()));
                    if (nameTaken) {
                        throw new IllegalStateException(NAME_TAKEN);
                    }

                    if (lobby.getPlayers().size() >= lobby.getMaxPlayers()) {
                        throw new IllegalStateException(LOBBY_FULL);
                    }

                    int slotIndex = findNextSlotIndex(lobby.getPlayers());
                    String playerToken = UUID.randomUUID().toString();
                    Instant now = Instant.now();

                    LobbyPlayer newPlayer = new LobbyPlayer(
                            request.accountID(),
                            displayName,
                            slotIndex,
                            playerToken,
                            now
                    );

                    lobby.getPlayers().add(newPlayer);
                    lobby.setHostAloneSince(null);

                    return dbHandler.updateLobby(lobby)
                            .invoke(ignored -> {
                                LOGGER.info("Player {} joined lobby {} at slot {}",
                                        displayName, lobbyCode, slotIndex);
                                broadcastLobbyUpdated(lobby);
                            })
                            .replaceWith(new JoinLobbyResponse(lobby, playerToken));
                });
    }

    /**
     * Removes a player from a waiting lobby. If the leaving player was the host,
     * the entire lobby is deleted. Hosts are never reassigned: a lobby without
     * its creator is not allowed to keep running under a different owner.
     *
     * @param lobbyCode the lobby to leave
     * @param request   identifies the leaving player
     * @return the lobby state, or the deleted lobby when the host left
     */
    public Uni<Lobby> leaveLobby(final String lobbyCode, final LeaveLobbyRequest request) {
        return dbHandler.findByCode(lobbyCode)
                .chain(lobby -> {
                    if (lobby.getStatus() != LobbyStatus.WAITING) {
                        throw new IllegalStateException("Cannot leave lobby " + lobbyCode + " in status " + lobby.getStatus());
                    }

                    LobbyPlayer player = findPlayerByToken(lobby, request.playerToken());
                    boolean hostLeft = isHost(lobby, player);
                    lobby.getPlayers().remove(player);

                    if (hostLeft || lobby.getPlayers().isEmpty()) {
                        return dbHandler.deleteLobby(lobbyCode)
                                .invoke(ignored -> {
                                    LOGGER.info("Deleted lobby {} ({})", lobbyCode,
                                            hostLeft ? "host left" : "no players remaining");
                                    closeLobby(lobby, hostLeft
                                            ? "Lobby closed because the host left" : "Lobby closed");
                                })
                                .replaceWith(lobby);
                    }

                    if (onlyHostRemains(lobby)) {
                        if (lobby.getHostAloneSince() == null) {
                            lobby.setHostAloneSince(Instant.now());
                        }
                    } else {
                        lobby.setHostAloneSince(null);
                    }

                    return dbHandler.updateLobby(lobby)
                            .invoke(ignored -> {
                                eventHub.disconnectPlayer(lobbyCode, request.playerToken(),
                                        "You left the lobby");
                                broadcastLobbyUpdated(lobby);
                            })
                            .replaceWith(lobby);
                });
    }

    /**
     * Kicks a player from a waiting lobby. Only the host may kick players, proven
     * by presenting the host's lobby token. The host themselves can never be kicked.
     * When the kick leaves the host alone in the lobby, the {@code hostAloneSince}
     * clock is started so the heartbeat can eventually clean up the empty lobby.
     *
     * @param lobbyCode the lobby to kick from
     * @param request   the caller's own token and the target's slot index
     * @return the updated lobby
     */
    public Uni<Lobby> kickPlayer(final String lobbyCode, final KickPlayerRequest request) {
        return dbHandler.findByCode(lobbyCode)
                .chain(lobby -> {
                    if (!isCallerHost(lobby, request.playerToken())) {
                        throw new IllegalStateException("Only the host can kick players");
                    }

                    LobbyPlayer target = lobby.getPlayers().stream()
                            .filter(p -> p.getSlotIndex() == request.targetSlotIndex())
                            .findFirst()
                            .orElseThrow(() -> new IllegalStateException(
                                    "Player at slot " + request.targetSlotIndex() + " not found in lobby " + lobbyCode));

                    if (isHost(lobby, target)) {
                        throw new IllegalStateException("The host cannot be kicked from the lobby");
                    }

                    if (lobby.getStatus() != LobbyStatus.WAITING) {
                        throw new IllegalStateException("Cannot kick players from lobby " + lobbyCode
                                + " in status " + lobby.getStatus());
                    }

                    lobby.getPlayers().remove(target);

                    if (onlyHostRemains(lobby)) {
                        if (lobby.getHostAloneSince() == null) {
                            lobby.setHostAloneSince(Instant.now());
                        }
                    } else {
                        lobby.setHostAloneSince(null);
                    }

                    return dbHandler.updateLobby(lobby)
                            .invoke(ignored -> {
                                LOGGER.info("Player {} kicked from lobby {}",
                                        target.getDisplayName(), lobbyCode);
                                eventHub.disconnectPlayer(lobbyCode, target.getPlayerToken(),
                                        "You were removed from the lobby");
                                broadcastLobbyUpdated(lobby);
                            })
                            .replaceWith(lobby);
                });
    }

    /**
     * Lists public summaries of waiting lobbies for the lobby browser. Results
     * are newest first. Private lobbies are included and marked as private, but
     * no passkey material is ever exposed.
     *
     * @param draftType     optional case-insensitive draft-type filter
     * @param availableOnly when true, only lobbies with at least one vacant slot
     * @param limit         maximum number of summaries to return
     * @return matching lobby summaries
     */
    public Uni<List<LobbySummary>> listLobbies(final String draftType, final boolean availableOnly,
                                               final int limit) {
        return dbHandler.findLobbiesByStatus(LobbyStatus.WAITING)
                .map(lobbies -> lobbies.stream()
                        .filter(lobby -> draftType == null || draftType.isBlank()
                                || lobby.getDraftType().equalsIgnoreCase(draftType.trim()))
                        .filter(lobby -> !availableOnly
                                || lobby.getPlayers() == null
                                || lobby.getPlayers().size() < lobby.getMaxPlayers())
                        .sorted(Comparator.comparing(Lobby::getCreatedAt,
                                Comparator.nullsFirst(Comparator.naturalOrder())).reversed())
                        .limit(Math.max(0, limit))
                        .map(LobbySummary::from)
                        .toList());
    }

    /**
     * Polls the current lobby state and updates the polling player's {@code lastPollAt}
     * timestamp for heartbeat tracking.
     *
     * @param lobbyCode   the lobby to poll
     * @param playerToken the token of the polling player, or {@code null}
     * @return the current {@link Lobby}
     */
    public Uni<Lobby> getLobby(final String lobbyCode, final String playerToken) {
        return dbHandler.findByCode(lobbyCode)
                .chain(lobby -> {
                    if (playerToken == null || playerToken.isBlank()) {
                        return Uni.createFrom().item(lobby);
                    }
                    // Persist the heartbeat instead of mutating only the
                    // in-memory copy, so stale-player cleanup can actually see
                    // REST fallback polling activity. The in-memory copy is
                    // updated too so the response reflects the same instant.
                    Instant now = Instant.now();
                    return dbHandler.touchPlayer(lobbyCode, playerToken, now)
                            .map(ignored -> {
                                lobby.getPlayers().stream()
                                        .filter(player -> playerToken.equals(player.getPlayerToken()))
                                        .findFirst()
                                        .ifPresent(player -> player.setLastPollAt(now));
                                return lobby;
                            });
                });
    }

    /**
     * Starts the game for a lobby. Validates the host identity (proven by the
     * host's lobby token) and player count, resolves the {@link DraftTypeHandler}
     * for the lobby's draft type, and delegates game creation to that handler.
     *
     * @param lobbyCode the lobby to start
     * @param request   the caller's own lobby token
     * @return the updated lobby with a populated {@code gameID}
     */
    public Uni<Lobby> startGame(final String lobbyCode, final StartGameRequest request) {
        return dbHandler.findByCode(lobbyCode)
                .chain(lobby -> {
                    if (lobby.getStatus() != LobbyStatus.WAITING) {
                        throw new IllegalStateException("Lobby " + lobbyCode + " has already been started");
                    }

                    if (!isCallerHost(lobby, request.playerToken())) {
                        throw new IllegalStateException("Only the host can start the game");
                    }

                    if (lobby.getPlayers().size() < lobby.getMinPlayers()) {
                        throw new IllegalStateException("Not enough players to start (have " +
                                lobby.getPlayers().size() + ", need " + lobby.getMinPlayers() + ")");
                    }

                    lobby.setStatus(LobbyStatus.STARTING);
                    return dbHandler.updateLobby(lobby).replaceWith(lobby);
                })
                .chain(lobby -> startWithHandler(lobby, lobbyCode));
    }

    /**
     * Resolves the draft-type handler and delegates game creation. Any failure
     * restores the lobby to WAITING before propagating.
     */
    private Uni<Lobby> startWithHandler(final Lobby lobby, final String lobbyCode) {
        String cubeID = (String) lobby.getConfig().get("cubeID");
        if (cubeID == null) {
            return revertToWaiting(lobby).chain(() -> Uni.createFrom().failure(
                    new IllegalStateException("cubeID is required in lobby config")));
        }
        if (!CUBE_ID_PATTERN.matcher(cubeID).matches()) {
            return revertToWaiting(lobby).chain(() -> Uni.createFrom().failure(
                    new IllegalStateException("cubeID in lobby config is invalid")));
        }

        DraftTypeHandler handler;
        try {
            handler = findHandler(lobby.getDraftType());
        } catch (IllegalStateException e) {
            return revertToWaiting(lobby).chain(() -> Uni.createFrom().failure(e));
        }

        List<LobbyPlayer> sortedPlayers = lobby.getPlayers().stream()
                .sorted(Comparator.comparingInt(LobbyPlayer::getSlotIndex))
                .toList();

        return handler.startGame(cubeID, sortedPlayers, lobby.getConfig())
                .map(gameID -> {
                    lobby.setGameID(gameID);
                    lobby.setStatus(LobbyStatus.STARTED);
                    return lobby;
                })
                .chain(started -> dbHandler.updateLobby(started)
                        .invoke(ignored -> broadcastLobbyUpdated(started))
                        .replaceWith(started))
                .invoke(started -> LOGGER.info("Lobby {} started game {}", lobbyCode, started.getGameID()))
                .onFailure().call(t -> revertToWaiting(lobby))
                .onFailure().transform(t -> {
                    LOGGER.error("Failed to start game for lobby {}: {}", lobbyCode, t.getMessage());
                    return new IllegalStateException("Game creation failed: " + t.getMessage());
                });
    }

    private Uni<Void> revertToWaiting(final Lobby lobby) {
        lobby.setStatus(LobbyStatus.WAITING);
        return dbHandler.updateLobby(lobby)
                .invoke(ignored -> broadcastLobbyUpdated(lobby));
    }

    /**
     * Periodic heartbeat that removes stale players from waiting lobbies.
     * A player is stale when their {@code lastPollAt} is older than
     * {@code lobby.cleanup.stale-player-timeout}. If the host is stale, the
     * entire lobby is deleted; hosts are never reassigned. Empty lobbies are
     * deleted immediately. Lobbies where the host has been alone for longer
     * than {@code lobby.cleanup.host-alone-timeout} are auto-deleted.
     */
    @Scheduled(every = "PT15S")
    Uni<Void> heartbeatCleanup() {
        Instant now = Instant.now();
        Instant staleCutoff = now.minus(cleanupSettings.stalePlayerTimeout());
        Instant aloneCutoff = now.minus(cleanupSettings.hostAloneTimeout());
        return dbHandler.findLobbiesByStatus(LobbyStatus.WAITING)
                .chain(lobbies -> cleanupLobby(lobbies, 0, staleCutoff, aloneCutoff));
    }

    /** Sequentially cleans up each waiting lobby, one reactive write at a time. */
    private Uni<Void> cleanupLobby(final List<Lobby> lobbies, final int index,
                                   final Instant staleCutoff, final Instant aloneCutoff) {
        if (index >= lobbies.size()) {
            return Uni.createFrom().voidItem();
        }
        Lobby lobby = lobbies.get(index);

        Optional<LobbyPlayer> hostBefore = findHostPlayer(lobby);
        List<LobbyPlayer> toRemove = lobby.getPlayers().stream()
                .filter(p -> p.getLastPollAt() == null || p.getLastPollAt().isBefore(staleCutoff))
                .toList();

        boolean hostRemoved = hostBefore.map(toRemove::contains).orElse(false);

        if (hostRemoved || hostBefore.isEmpty()) {
            return dbHandler.deleteLobby(lobby.getLobbyCode())
                    .invoke(ignored -> {
                        LOGGER.info("Heartbeat: deleted lobby {} (host missing)", lobby.getLobbyCode());
                        closeLobby(lobby, "Lobby closed after host inactivity");
                    })
                    .chain(() -> cleanupLobby(lobbies, index + 1, staleCutoff, aloneCutoff));
        }

        if (!toRemove.isEmpty()) {
            LOGGER.info("Heartbeat: removing {} stale player(s) from lobby {}",
                    toRemove.size(), lobby.getLobbyCode());
            lobby.getPlayers().removeAll(toRemove);
        }

        if (lobby.getPlayers().isEmpty()) {
            return dbHandler.deleteLobby(lobby.getLobbyCode())
                    .invoke(ignored -> {
                        LOGGER.info("Heartbeat: deleted empty lobby {}", lobby.getLobbyCode());
                        closeLobby(lobby, "Lobby closed after inactivity");
                    })
                    .chain(() -> cleanupLobby(lobbies, index + 1, staleCutoff, aloneCutoff));
        }

        boolean hostAloneChanged = false;
        if (onlyHostRemains(lobby)) {
            if (lobby.getHostAloneSince() == null) {
                // Older documents may not have a persisted clock yet. Persist
                // the transition instead of resetting it on every sweep.
                lobby.setHostAloneSince(Instant.now());
                hostAloneChanged = true;
            } else if (lobby.getHostAloneSince().isBefore(aloneCutoff)) {
                return dbHandler.deleteLobby(lobby.getLobbyCode())
                        .invoke(ignored -> {
                            LOGGER.info("Heartbeat: deleted lobby {} (host alone too long)",
                                    lobby.getLobbyCode());
                            closeLobby(lobby, "Lobby closed after inactivity");
                        })
                        .chain(() -> cleanupLobby(lobbies, index + 1, staleCutoff, aloneCutoff));
            }
        } else if (lobby.getHostAloneSince() != null) {
            // Another player is present again, so the host-alone clock is no
            // longer meaningful.
            lobby.setHostAloneSince(null);
            hostAloneChanged = true;
        }

        Uni<Void> write = (!toRemove.isEmpty() || hostAloneChanged)
                ? dbHandler.updateLobby(lobby)
                        .invoke(ignored -> {
                            toRemove.forEach(player -> eventHub.disconnectPlayer(
                                    lobby.getLobbyCode(), player.getPlayerToken(),
                                    "Removed from lobby after inactivity"));
                            broadcastLobbyUpdated(lobby);
                        })
                : Uni.createFrom().voidItem();
        return write.chain(() -> cleanupLobby(lobbies, index + 1, staleCutoff, aloneCutoff));
    }

    /**
     * Hourly hard cleanup that deletes any lobby older than
     * {@code lobby.cleanup.max-lobby-age}, regardless of status. This is the
     * safety net for lobbies that would otherwise be missed by the heartbeat
     * rules (for example abandoned documents or long-lived host-only lobbies).
     */
    @Scheduled(every = "PT1H")
    Uni<Void> maxLifetimeCleanup() {
        Instant cutoff = Instant.now().minus(cleanupSettings.maxLobbyAge());
        return dbHandler.findLobbiesCreatedBefore(cutoff)
                .chain(lobbies -> deleteExpiredLobbies(lobbies, 0));
    }

    private Uni<Void> deleteExpiredLobbies(final List<Lobby> lobbies, final int index) {
        if (index >= lobbies.size()) {
            return Uni.createFrom().voidItem();
        }
        Lobby lobby = lobbies.get(index);
        return dbHandler.deleteLobby(lobby.getLobbyCode())
                .invoke(ignored -> {
                    LOGGER.info("Max-lifetime cleanup: deleted lobby {} (created at {})",
                            lobby.getLobbyCode(), lobby.getCreatedAt());
                    closeLobby(lobby, "Lobby expired");
                })
                .chain(() -> deleteExpiredLobbies(lobbies, index + 1));
    }

    private Uni<String> generateUniqueCode(final int attempt) {
        if (attempt >= MAX_CODE_ATTEMPTS) {
            return Uni.createFrom().failure(new IllegalStateException(
                    "Unable to generate unique lobby code after " + MAX_CODE_ATTEMPTS + " attempts"));
        }
        String code = generateCode();
        return dbHandler.lobbyExists(code)
                .chain(exists -> exists
                        ? generateUniqueCode(attempt + 1)
                        : Uni.createFrom().item(code));
    }

    private static String generateCode() {
        StringBuilder sb = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            sb.append(CODE_CHARS.charAt(RANDOM.nextInt(CODE_CHARS.length())));
        }
        return sb.toString();
    }

    private DraftTypeHandler findHandler(final String draftType) {
        return draftTypeHandlers.stream()
                .filter(handler -> handler.draftType().equalsIgnoreCase(draftType))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Unsupported draft type: " + draftType));
    }

    private void broadcastLobbyUpdated(final Lobby lobby) {
        if (lobby == null) {
            return;
        }
        eventHub.broadcastUpdated(lobby, hostSlotIndex(lobby));
        if (lobby.getStatus() == LobbyStatus.WAITING) {
            directoryHub.upsert(lobby);
        } else {
            directoryHub.removed(lobby.getLobbyCode());
        }
    }

    private void closeLobby(final Lobby lobby, final String message) {
        eventHub.broadcastClosed(lobby.getLobbyCode(), message);
        directoryHub.removed(lobby.getLobbyCode());
    }

    private static String trimToNull(final String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String defaultDisplayName(final String value) {
        String trimmed = trimToNull(value);
        return trimmed != null ? trimmed : ANONYMOUS_PLAYER;
    }

    private static int findNextSlotIndex(final List<LobbyPlayer> players) {
        return players.stream()
                .mapToInt(LobbyPlayer::getSlotIndex)
                .max()
                .orElse(-1) + 1;
    }

    /**
     * Locates a player by their lobby token. A token is always assigned on create
     * or join, and its possession is the proof of identity required to leave a
     * lobby — a raw account ID alone can never be used to remove another player.
     */
    private static LobbyPlayer findPlayerByToken(final Lobby lobby, final String playerToken) {
        if (playerToken == null || playerToken.isBlank()) {
            throw new IllegalStateException("playerToken is required to leave the lobby");
        }
        return lobby.getPlayers().stream()
                .filter(p -> playerToken.equals(p.getPlayerToken()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "No player in lobby " + lobby.getLobbyCode() + " matches the provided token"));
    }

    /**
     * Determines whether a player is the lobby host. Handles both authenticated hosts
     * (matched by account ID) and guest hosts (whose {@code hostAccountID} is stored
     * as a hashed {@code guest-<digest>} marker to avoid leaking the bearer token).
     */
    private static boolean isHost(final Lobby lobby, final LobbyPlayer player) {
        String hostID = lobby.getHostAccountID();
        if (hostID == null) {
            return false;
        }
        if (hostID.equals(player.getAccountID())) {
            return true;
        }
        return player.getPlayerToken() != null && hostID.equals(GuestIdentity.id(player.getPlayerToken()));
    }

    /**
     * Locates the current host player in the lobby, if any. Authenticated hosts are
     * matched by account ID; guest hosts are matched by the hashed {@code guest-<digest>}
     * marker stored in {@code hostAccountID}.
     */
    private static Optional<LobbyPlayer> findHostPlayer(final Lobby lobby) {
        return lobby.getPlayers().stream()
                .filter(player -> isHost(lobby, player))
                .findFirst();
    }

    /**
     * Resolves the current host's slot index. Clients cannot reliably derive
     * this from {@code hostAccountID} for guest hosts, whose account ID is a
     * hashed marker rather than a player-visible value.
     *
     * @param lobby the lobby
     * @return the host slot index, or {@code null} when no host is present
     */
    public static Integer hostSlotIndex(final Lobby lobby) {
        return findHostPlayer(lobby)
                .map(LobbyPlayer::getSlotIndex)
                .orElse(null);
    }

    /**
     * Verifies that the presented lobby token belongs to the current host. Host
     * identity is never taken from the request body — it must be proven by possession
     * of the host's token.
     */
    private static boolean isCallerHost(final Lobby lobby, final String callerToken) {
        if (callerToken == null) {
            return false;
        }
        return findHostPlayer(lobby)
                .map(host -> callerToken.equals(host.getPlayerToken()))
                .orElse(false);
    }

    private static boolean onlyHostRemains(final Lobby lobby) {
        if (lobby.getPlayers().size() != 1) {
            return false;
        }
        return findHostPlayer(lobby)
                .map(host -> host == lobby.getPlayers().get(0))
                .orElse(false);
    }
}
