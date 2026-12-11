package org.magic.common.cube;

import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;

import io.smallrye.mutiny.Uni;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/**
 * Public REST resource for looking up basic CubeCobra cube metadata without
 * downloading the full cube payload into the browser.
 */
@Path("/cube")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Cube", description = "Basic CubeCobra cube metadata for lobby setup.")
public class CubeResource {

    private final CubeInfoService cubeInfoService;

    public CubeResource(final CubeInfoService cubeInfoService) {
        this.cubeInfoService = cubeInfoService;
    }

    /**
     * Returns the cube's name and mainboard card count.
     *
     * @param cubeID the CubeCobra cube identifier
     * @return the cube metadata
     */
    @GET
    @Path("/{cubeID}")
    @Operation(summary = "Look up cube metadata",
            description = "Returns the cube name and mainboard card count for a CubeCobra cube ID. " +
                    "Returns 400 for an invalid ID, 404 when the cube is missing, and 502 when CubeCobra " +
                    "cannot be reached.")
    public Uni<CubeInfo> getCube(
            @PathParam("cubeID")
            @Size(max = 64)
            @Pattern(regexp = "[A-Za-z0-9._-]+", message = "must contain only letters, digits, '.', '_' or '-'")
            final String cubeID) {
        return cubeInfoService.getCubeInfo(cubeID);
    }
}
