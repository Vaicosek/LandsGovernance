package dev.abex.gov.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ShopDefaultsTest {
    @Test void partialUpdatesAndTrailingArgumentsPreserveOtherSettings() {
        ShopDefaults d = ShopDefaults.INITIAL.update(new String[]{"buy", "10", "sell", "4"});
        assertEquals(new ShopDefaults(3, 10, 4), d.update(new String[]{"qty", "3"}));
        assertEquals(d, d.trailing(new String[]{}));
        assertEquals(new ShopDefaults(5, 10, 4), d.trailing(new String[]{"5"}));
        assertEquals(new ShopDefaults(7, -1, 4), d.trailing(new String[]{"7", "-"}));
        assertEquals(new ShopDefaults(9, 0.01, -1), d.trailing(new String[]{"9", "0.01", "-"}));
    }
    @Test void signsUseDefaultsAndExplicitOff() {
        ShopDefaults d = new ShopDefaults(3, 10, 4);
        assertEquals(d, d.sign("", "", ""));
        assertEquals(new ShopDefaults(5, 10, -1), d.sign("5", "10:-", ""));
        assertEquals(new ShopDefaults(3, -1, 0.01), d.sign("", "-:0.01", ""));
    }
    @Test void rejectsInvalidInputWithoutChangingDefaults() {
        ShopDefaults d = new ShopDefaults(3, 10, 4);
        for (String bad : new String[]{"NaN", "Infinity", "-2", "-1", "1000001", "oops"})
            assertThrows(IllegalArgumentException.class, () -> d.update(new String[]{"buy", bad}));
        for (String bad : new String[]{"0", "65", "1.5", "999999999999999"})
            assertThrows(IllegalArgumentException.class, () -> d.sign(bad, "", ""));
        for (String bad : new String[]{"10", "10:", ":4", "1:2:3"})
            assertThrows(IllegalArgumentException.class, () -> d.sign("", bad, ""));
        assertThrows(IllegalArgumentException.class, () -> d.sign("", "", "extra"));
        assertThrows(IllegalArgumentException.class, () -> d.update(new String[]{"qty"}));
        assertThrows(IllegalArgumentException.class, () -> d.update(new String[]{"item", "stone"}));
        assertEquals(new ShopDefaults(3, 10, 4), d);
    }
    @Test void defaultsPersistPerPlayerAndOldFilesLoad(@TempDir Path dir) throws Exception {
        JsonStore store = new JsonStore(dir.resolve("data.json"));
        Files.writeString(dir.resolve("data.json"), "{}");
        assertTrue(store.load().shopDefaults.isEmpty());
        GovData data = store.load(); UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        data.shopDefaults.put(a, new ShopDefaults(7, 10, 4));
        data.shopDefaults.put(b, new ShopDefaults(1, -1, 2)); store.save(data);
        assertEquals(data.shopDefaults, store.load().shopDefaults);
        assertEquals(new ShopDefaults(1, -1, -1), ShopDefaults.INITIAL);
    }

    @Test void rejectsFractionalCentsEverySetupRouteWithTypingHelp() {
        for (String value : new String[]{"0", "0.004", "0.005", "1.001"}) {
            var d = new ShopDefaults(1, 1, -1);
            for (Runnable action : new Runnable[]{
                    () -> d.update(new String[]{"buy", value}),
                    () -> d.trailing(new String[]{"1", value, "-"}),
                    () -> d.sign("1", value + ":-", "")}) {
                var ex = assertThrows(IllegalArgumentException.class, action::run);
                assertTrue(ex.getMessage().contains("1.25"));
            }
        }
    }

}
