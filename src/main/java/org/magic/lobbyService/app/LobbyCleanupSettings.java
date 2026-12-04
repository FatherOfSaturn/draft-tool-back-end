package org.magic.lobbyService.app;

import java.time.Duration;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Configurable timing rules for lobby cleanup.
 *
 * <p>Durations are validated at startup so a misconfigured deployment fails
 * fast instead of silently disabling cleanup.</p>
 */
@ApplicationScoped
public class LobbyCleanupSettings {

    private final Duration stalePlayerTimeout;
    private final Duration hostAloneTimeout;
    private final Duration maxLobbyAge;

    @Inject
    public LobbyCleanupSettings(
            @ConfigProperty(name = "lobby.cleanup.stale-player-timeout",
                    defaultValue = "PT60S") final Duration stalePlayerTimeout,
            @ConfigProperty(name = "lobby.cleanup.host-alone-timeout",
                    defaultValue = "PT5M") final Duration hostAloneTimeout,
            @ConfigProperty(name = "lobby.cleanup.max-lobby-age",
                    defaultValue = "PT1H") final Duration maxLobbyAge) {
        this.stalePlayerTimeout = requirePositive("lobby.cleanup.stale-player-timeout", stalePlayerTimeout);
        this.hostAloneTimeout = requirePositive("lobby.cleanup.host-alone-timeout", hostAloneTimeout);
        this.maxLobbyAge = requirePositive("lobby.cleanup.max-lobby-age", maxLobbyAge);
    }

    /**
     * @return how long a player may go without a heartbeat before removal
     */
    public Duration stalePlayerTimeout() {
        return stalePlayerTimeout;
    }

    /**
     * @return how long a lobby may have only its host before auto-deletion
     */
    public Duration hostAloneTimeout() {
        return hostAloneTimeout;
    }

    /**
     * @return the hard upper bound on a lobby's lifetime
     */
    public Duration maxLobbyAge() {
        return maxLobbyAge;
    }

    private static Duration requirePositive(final String name, final Duration value) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be a positive duration");
        }
        return value;
    }
}
