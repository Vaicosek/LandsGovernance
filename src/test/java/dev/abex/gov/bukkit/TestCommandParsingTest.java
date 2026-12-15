package dev.abex.gov.bukkit;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class TestCommandParsingTest {
    @Test void parsesFlagsNegativeCoordinatesAndSignSpacesAndEmptyLines() {
        var r=TestCommands.parse(new String[]{"test","click","Bot","-2","64","3","left","sneak"});
        assertEquals(-2,r.x()); assertTrue(r.left()); assertTrue(r.sneak());
        var sign=TestCommands.parse(new String[]{"test","sign","Bot","1","64","2","[shop","city]|||"});
        assertEquals("[shop city]|||",sign.text());
        assertEquals("off",TestCommands.parse(new String[]{"test","look","Bot","off"}).text());
        assertEquals("c shop default buy 10",TestCommands.parse(new String[]{"test","as","Bot","/c","shop","default","buy","10"}).text());
    }
    @Test void rejectsMalformedRequests() {
        for(String s:List.of("test", "test inv Bot extra", "test click Bot 1.5 64 0", "test click Bot 1 64 0 sneak sneak", "test click Bot 1 64 0 typo", "test look Bot 1 64 0 extra", "test sign Bot 1 64 0 a|b|c", "test as Bot", "test unknown Bot"))
            assertThrows(IllegalArgumentException.class,()->TestCommands.parse(s.split(" ")),s);
    }
}
