package org.magic.common.cube;

import org.magic.common.card.Cube;

import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

/**
 * Resolves basic cube metadata for lobby setup and the public cube lookup
 * endpoint. It deliberately returns only the name and mainboard card count so
 * callers never receive a full cube payload.
 */
@ApplicationScoped
public class CubeInfoService {

    private final CubeDownloader cubeDownloader;

    @Inject
    public CubeInfoService(final CubeDownloader cubeDownloader) {
        this.cubeDownloader = cubeDownloader;
    }

    /**
     * Fetches a cube and exposes its name and mainboard card count.
     *
     * @param cubeID the CubeCobra cube identifier
     * @return the cube metadata
     */
    public Uni<CubeInfo> getCubeInfo(final String cubeID) {
        // Search traffic hits this path, so it must not log: a miss is an
        // ordinary result, and anything else maps to a client-safe status.
        return cubeDownloader.getCubeForCubeID(cubeID)
                .map(cube -> toInfo(cubeID, cube))
                .onFailure().transform(t -> mapLookupFailure(cubeID, t));
    }

    private static CubeInfo toInfo(final String cubeID, final Cube cube) {
        if (cube == null || cube.getName() == null || cube.getName().isBlank()) {
            throw new WebApplicationException("Cube data is missing a name",
                    Response.Status.BAD_GATEWAY);
        }
        int cardCount = cube.getCards().getMainboard().size();
        return new CubeInfo(cubeID, cube.getName(), cardCount);
    }

    private static Throwable mapLookupFailure(final String cubeID, final Throwable failure) {
        if (failure instanceof NotFoundException
                || failure instanceof WebApplicationException webApplicationException
                && webApplicationException.getResponse() != null
                && webApplicationException.getResponse().getStatus() == Response.Status.NOT_FOUND.getStatusCode()) {
            return new NotFoundException("Cube not found with ID: " + cubeID + ".");
        }
        return new WebApplicationException("Unable to load cube metadata for " + cubeID,
                Response.Status.BAD_GATEWAY);
    }
}
