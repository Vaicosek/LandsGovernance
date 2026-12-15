package dev.abex.gov.core;

/** Click routing, independent of Bukkit. */
public final class ShopClick {
    private ShopClick() {}
    public enum Action { OPEN, BUY, SELL }
    public static Action decide(boolean canAccess, boolean bypass, boolean left) {
        return canAccess || bypass ? Action.OPEN : left ? Action.SELL : Action.BUY;
    }
}
