package dev.abex.gov.core;

/**
 * Claim limits. minDistance: free chunks kept between two different cities (new cities, claims and outposts; 0 = off).
 * Outposts: chunks claimed apart from the city, at outpostCost from the treasury, at most maxOutposts.
 */
public record ClaimSettings(int baseChunks, int chunksPerMember, int minDistance, double outpostCost, int maxOutposts) {
    public ClaimSettings(int baseChunks, int chunksPerMember) { this(baseChunks, chunksPerMember, 0, 500, 2); }
}
