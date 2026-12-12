package org.magic.common.cube;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

import java.util.Collections;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.magic.common.card.Card;
import org.magic.common.card.CardsInCube;
import org.magic.common.card.Cube;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.smallrye.mutiny.Uni;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

@ExtendWith(MockitoExtension.class)
class CubeInfoServiceTest {

    @Mock
    CubeDownloader cubeDownloader;

    @Test
    void returnsNameAndMainboardCardCount() {
        Cube cube = new Cube("Test Cube",
                new CardsInCube(Collections.nCopies(360, (Card) null)));
        when(cubeDownloader.getCubeForCubeID("cube-1"))
                .thenReturn(Uni.createFrom().item(cube));

        CubeInfo info = new CubeInfoService(cubeDownloader).getCubeInfo("cube-1").await().indefinitely();

        assertEquals("cube-1", info.cubeID());
        assertEquals("Test Cube", info.cubeName());
        assertEquals(360, info.cardCount());
    }

    @Test
    void mapsNotFoundTo404() {
        when(cubeDownloader.getCubeForCubeID("missing"))
                .thenReturn(Uni.createFrom().failure(
                        new WebApplicationException(Response.Status.NOT_FOUND)));

        CubeInfoService service = new CubeInfoService(cubeDownloader);

        NotFoundException failure = assertThrows(NotFoundException.class,
                () -> service.getCubeInfo("missing").await().indefinitely());
        assertEquals("Cube not found with ID: missing.", failure.getMessage());
    }

    @Test
    void mapsUpstreamFailureTo502() {
        when(cubeDownloader.getCubeForCubeID("cube-1"))
                .thenReturn(Uni.createFrom().failure(new RuntimeException("boom")));

        CubeInfoService service = new CubeInfoService(cubeDownloader);

        WebApplicationException failure = assertThrows(WebApplicationException.class,
                () -> service.getCubeInfo("cube-1").await().indefinitely());
        assertEquals(502, failure.getResponse().getStatus());
    }
}
