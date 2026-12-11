package org.magic.common.cube;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * Lightweight public metadata for a CubeCobra cube.
 *
 * @param cubeID    the requested cube identifier
 * @param cubeName  the cube's display name
 * @param cardCount number of cards in the cube's mainboard
 */
@JsonPropertyOrder({ "cubeID", "cubeName", "cardCount" })
public record CubeInfo(
        @JsonProperty("cubeID") String cubeID,
        @JsonProperty("cubeName") String cubeName,
        @JsonProperty("cardCount") int cardCount) {
}
