package dev.abex.gov.core;
import java.util.*;
/** Realm city membership is timestamped; city membership itself remains authoritative. */
public final class Realm {
 public String name, capital;
 public UUID ruler;
 public Map<String,Long> cities=new LinkedHashMap<>();
 public Map<UUID,String> roles=new LinkedHashMap<>();
 public Map<String,Integer> unpaid=new HashMap<>();
 public Map<String,Double> withdrawn=new HashMap<>();
 public double balance, tax, spawnFee;
 /** Display name set by /c realm rename (null = the plain name). */
 public String displayName;
 public Long renamedAt;
 public String shown(){return displayName==null?name:displayName;}
 /** A tax increase waits 24 h: the new rate and when it starts (0 = none pending). */
 public double pendingTax;
 public long taxAt;
 public boolean publicSpawn;
 /** Message shown to members; null = none. */
 public String board;
 /** True = any city owner may join without an invitation. */
 public boolean open;
 /** Days the realm could not pay its per-city upkeep. */
 public int upkeepStrikes;
 public Spot spawn;
 public List<LedgerEntry> ledger=new ArrayList<>();
}
