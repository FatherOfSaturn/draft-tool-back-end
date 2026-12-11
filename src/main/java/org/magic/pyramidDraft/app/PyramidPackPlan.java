package org.magic.pyramidDraft.app;

/**
 * Immutable pyramid pack distribution for a cube size band.
 *
 * <p>This is the single source of truth shared by lobby validation and pack
 * creation so a lobby cannot be accepted with a cube that will fail to deal
 * packs later.</p>
 *
 * @param packsOf3  number of 3-card packs per player
 * @param packsOf7  number of 7-card packs per player
 * @param packsOf9  number of 9-card packs per player
 * @param packsOf11 number of 11-card packs per player
 */
public record PyramidPackPlan(int packsOf3, int packsOf7, int packsOf9, int packsOf11) {

    /** The minimum cube size supported by pyramid draft. */
    public static final int MIN_CUBE_SIZE = 329;

    /**
     * Determines the pack distribution for a cube size.
     *
     * @param cubeSize number of mainboard cards in the cube
     * @return the matching pack plan
     * @throws IllegalArgumentException when the cube is outside the supported range
     */
    public static PyramidPackPlan forCubeSize(final int cubeSize) {
        if (cubeSize > 490) {
            return new PyramidPackPlan(8, 8, 8, 8);
        }
        if (cubeSize > 410) {
            return new PyramidPackPlan(6, 4, 8, 8);
        }
        if (cubeSize > 328) {
            return new PyramidPackPlan(4, 4, 4, 8);
        }
        throw new IllegalArgumentException("Number of cards in cube is outside supported range");
    }

    /** @return total cards required for one player's packs */
    public int cardsPerPlayer() {
        return packsOf3 * 3 + packsOf7 * 7 + packsOf9 * 9 + packsOf11 * 11;
    }

    /** @return total cards required for both pyramid players */
    public int totalCardsRequired() {
        return cardsPerPlayer() * 2;
    }
}
