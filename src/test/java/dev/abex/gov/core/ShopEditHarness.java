package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import com.google.gson.Gson;

/** Launched by mcbot's integration test, using real HTTP and MockBukkit blocks. */
public class ShopEditHarness {
    public static void main(String[] args) throws Exception {
        var harness = new ShopSetupTest();
        try {
            harness.setup();
            harness.world.loadChunk(0, 0);
            var chest = harness.chest(3); harness.sign(chest,"[shop]","2","10:4","");
            Shop shop = harness.shop(chest);
            shop.owner = UUID.fromString(args[3]);
            long now = Long.parseLong(args[2]);
            try (var client = HttpClient.newHttpClient()) {
                var response = client.send(ShopEdits.poll(args[0],"market","test-market-secret","cities",now),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) throw new AssertionError("Poll status " + response.statusCode());
                var edits = ShopEdits.parse(response.body()).edits();
                if (edits.length != 1) throw new AssertionError("Expected exactly one pending edit");
                var ack = ShopEdits.apply(harness.data,"cities",edits[0],now,harness.commands::applyWebEdit);
                if (!ack.ok()) throw new AssertionError(ack.reason());
                if (!harness.plugin.saveForEdits()) throw new AssertionError("Save failed");
                var loaded = new JsonStore(harness.plugin.getDataFolder().toPath().resolve("data.json")).load();
                ShopEdits.apply(loaded,"cities",edits[0],now,e -> { throw new AssertionError("Replayed edit applied twice"); });
                for (int i=0;i<2;i++) {
                    var sent = client.send(ShopEdits.ack(args[0],"market","test-market-secret",ack,now), HttpResponse.BodyHandlers.ofString());
                    if (sent.statusCode()!=200) throw new AssertionError("Ack status " + sent.statusCode());
                }
                var sign = (Sign)harness.world.getBlockAt(3,65,10).getState();
                var plain = PlainTextComponentSerializer.plainText();
                Files.writeString(Path.of(args[1]), new Gson().toJson(Map.of("qty",shop.qty,"buy",shop.buy,"sell",shop.sell,
                        "sign_qty",plain.serialize(sign.getSide(Side.FRONT).line(1)),
                        "sign_prices",plain.serialize(sign.getSide(Side.FRONT).line(2)))));
            }
        } finally { harness.cleanup(); }
    }
}
