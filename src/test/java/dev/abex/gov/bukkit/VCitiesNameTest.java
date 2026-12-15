package dev.abex.gov.bukkit;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.*;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

/** Product name is "V Cities" in everything a player sees; id, data folder and config keys stay "Cities". */
class VCitiesNameTest {
    private static final Pattern LITERAL = Pattern.compile("\"((?:[^\"\\\n]|\\.)*)\"");
    private static final Pattern PLAIN_CITIES = Pattern.compile("(?<!V )(?<![A-Za-z-])Cities(?![A-Za-z-])");

    @Test
    void chatPrefixSaysVCities() {
        String prefix = PlainTextComponentSerializer.plainText().serialize(Msg.prefix());
        assertTrue(prefix.startsWith("V Cities"), prefix);
    }

    @Test
    void pluginYmlDescriptionsSayVCitiesAndIdStaysCities() throws Exception {
        String yml = Files.readString(Path.of("src/main/resources/plugin.yml"));
        assertTrue(yml.lines().anyMatch(l -> l.equals("name: Cities")), "plugin id must stay Cities");
        String desc = yml.lines().filter(l -> l.startsWith("description:")).findFirst().orElseThrow();
        assertTrue(desc.startsWith("description: V Cities"), desc);
    }

    @Test
    void noPlayerFacingLiteralSaysPlainCities() throws Exception {
        List<String> bad = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                int n = 0;
                for (String line : Files.readAllLines(f)) {
                    n++;
                    if (line.trim().startsWith("//")) continue;
                    Matcher m = LITERAL.matcher(line);
                    while (m.find()) {
                        String s = m.group(1);
                        if (s.startsWith("X-Cities-") || s.equals("Cities-data-writer")) continue; // wire header / thread id
                        if (PLAIN_CITIES.matcher(s).find()) bad.add(f.getFileName() + ":" + n + " " + s);
                    }
                }
            }
        }
        assertTrue(bad.isEmpty(), "plain 'Cities' in player-facing text: " + bad);
    }
}
