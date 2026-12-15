package dev.abex.gov.core;

/** One depot credit as the shop web page shows it: role is "supplier" or "owner". */
public record DepotPayout(long time_ms, String depot, String item, int qty, double coins, String role) {}
