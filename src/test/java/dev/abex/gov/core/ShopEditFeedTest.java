package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import org.junit.jupiter.api.*;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ShopEditFeedTest {
    ShopSetupTest fixture;
    @BeforeEach void setup() throws Exception { fixture=new ShopSetupTest(); fixture.setup(); }
    @AfterEach void cleanup() { fixture.cleanup(); }
    @Test void lostAcksDoNotResaveButFailedPersistenceRetriesBeforeAck() {
        var feed=new ShopEditFeed(fixture.plugin,fixture.data);
        var edit=new ShopEdits.Edit(UUID.randomUUID().toString(),"cities",UUID.randomUUID().toString(),"world:1:2:3","oak_log",1,1,-1,60000);
        var edits=new ShopEdits.Edit[]{edit};
        var changes=new AtomicInteger(); var saves=new AtomicInteger();
        java.util.function.Function<ShopEdits.Edit,Result> change=e->{changes.incrementAndGet();return Result.ok("ok");};
        assertTrue(feed.applyDurably(edits,0,change,()->{saves.incrementAndGet();return false;}).isEmpty());
        assertTrue(feed.applyDurably(edits,0,change,()->{saves.incrementAndGet();return false;}).isEmpty());
        assertEquals(1,feed.applyDurably(edits,0,change,()->{saves.incrementAndGet();return true;}).size());
        for(int i=0;i<3;i++) assertEquals(1,feed.applyDurably(edits,0,change,()->{fail("Replay must not save");return false;}).size());
        assertEquals(1,changes.get()); assertEquals(3,saves.get());
    }
}
