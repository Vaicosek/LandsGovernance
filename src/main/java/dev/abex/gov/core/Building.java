package dev.abex.gov.core;

import java.util.UUID;

/** A special building registered inside a city's claims: a scanned box that must keep its required blocks. */
public final class Building {
    public String id;
    /** Type id from config (buildings.types.<id>). */
    public String type;
    public String world;
    public int minX, minY, minZ, maxX, maxY, maxZ;
    public UUID owner;
    public long created;
    /** True when a required block was removed: the points stop until /c building check passes again. */
    public boolean broken;
    /** What was missing at the last check. */
    public String missing;
    /** Where a boat appears for a harbor (world-less block position inside the box), or null. */
    public int[] spawn;

    public boolean contains(String w, int x, int y, int z) {
        return world.equals(w) && x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    public boolean overlaps(Building o) {
        return world.equals(o.world) && minX <= o.maxX && maxX >= o.minX && minY <= o.maxY && maxY >= o.minY && minZ <= o.maxZ && maxZ >= o.minZ;
    }

    public boolean overlaps(String w, int x0, int y0, int z0, int x1, int y1, int z1) {
        return world.equals(w) && minX <= x1 && maxX >= x0 && minY <= y1 && maxY >= y0 && minZ <= z1 && maxZ >= z0;
    }
}
