package dev.abex.gov.bukkit;

import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

/** Mock players with their own address: MockBukkit picks a random one in a small range, so two players sometimes shared an IP and the one-city-per-IP rule refused the second city (the flaky CityPagesTest and RealmEstatePagesTest). */
public final class TestPlayers {
    private static final AtomicInteger NEXT = new AtomicInteger(1);

    private TestPlayers() { }

    private static PlayerMock own(PlayerMock p) {
        int n = NEXT.getAndIncrement();
        p.setAddress(new InetSocketAddress("10." + ((n >> 16) & 255) + "." + ((n >> 8) & 255) + "." + (n & 255), 25565));
        return p;
    }

    public static PlayerMock add(ServerMock server) { return own(server.addPlayer()); }

    public static PlayerMock add(ServerMock server, String name) { return own(server.addPlayer(name)); }
}
