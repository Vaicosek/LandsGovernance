package dev.abex.gov.core;

import java.util.*;

/** A city storage sorter: the input chest (key) feeds target chests holding the same item, else the overflow chest. */
public final class Sorter {
    public String key;          // input chest, world:x:y:z (canonical half for double chests)
    public String city;
    public UUID owner;
    public List<String> targets = new ArrayList<>();
    public String overflow;     // optional
    /** Set when nothing fits; cleared by touching the sorter again. Players are told once. */
    public boolean blocked;
}
