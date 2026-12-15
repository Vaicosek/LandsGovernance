package dev.abex.gov.bukkit;

import dev.abex.gov.core.*;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.chat.ChatRenderer;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.*;
import org.mockbukkit.mockbukkit.*;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CitiesChatRegressionTest {
    ServerMock server;
    GovPlugin plugin;
    LandBook book;
    PlayerMock owner, member, outsider;
    @BeforeEach void setup() throws Exception {
        server=MockBukkit.mock(); server.addSimpleWorld("world");
        owner=TestPlayers.add(server, "Mayor"); member=TestPlayers.add(server, "Member"); outsider=TestPlayers.add(server, "Visitor");
        plugin=MockBukkit.load(GovPlugin.class);
        var field=GovPlugin.class.getDeclaredField("book"); field.setAccessible(true); book=(LandBook)field.get(plugin);
        assertTrue(book.create(owner.getUniqueId(),"City",new ChunkPos("world",0,0),0).ok());
        book.land("City").orElseThrow().members.put(member.getUniqueId(),book.roles().lowest());
    }
    @AfterEach void teardown(){MockBukkit.unmock();}
    void enableCityChat(){plugin.features.command(member,"chat",new String[]{"chat"});}
    void drain(PlayerMock p){while(p.nextMessage()!=null) {}}
    List<String> messages(PlayerMock p){List<String> lines=new ArrayList<>();String line;while((line=p.nextMessage())!=null)lines.add(line);return lines;}
    AsyncChatEvent message() {
        Component text=Component.text("still here");
        return new AsyncChatEvent(false,member,new HashSet<Audience>(Set.of(owner,member,outsider)),
                ChatRenderer.viewerUnaware((source,name,body)->body),text,text,SignedMessage.system("still here",text));
    }
    @Test void staleCityModeFallsBackToPublicAndTurnsOff() {
        enableCityChat();
        assertTrue(book.kick(owner.getUniqueId(),"City",member.getUniqueId(),1).ok());
        drain(member);drain(outsider);
        var event=message();plugin.features.asyncChat(event);server.getScheduler().performOneTick();
        assertTrue(messages(member).stream().anyMatch(s->s.contains("You are no longer in a city, so city chat is off.")));
        assertTrue(messages(outsider).stream().anyMatch(s->s.contains("still here")));
        var next=message();plugin.features.asyncChat(next);assertFalse(next.isCancelled());
    }
    @Test void membershipLostAfterAsyncCaptureStillPublishesMessage() {
        enableCityChat();drain(outsider);
        var event=message();plugin.features.asyncChat(event);
        assertTrue(book.ban(owner.getUniqueId(),"City",member.getUniqueId(),1).ok());
        plugin.features.clearInvalidChatModes();
        server.getScheduler().performOneTick();
        assertTrue(messages(outsider).stream().anyMatch(s->s.contains("still here")));
    }
    @Test void kickAndBanCommandsClearModeImmediately() {
        for(String command:List.of("kick","ban")) {
            book.land("City").orElseThrow().members.put(member.getUniqueId(),book.roles().lowest());
            enableCityChat();drain(member);
            assertTrue(server.dispatchCommand(owner,"c "+command+" Member"));
            assertTrue(messages(member).stream().anyMatch(s->s.contains("city chat is off.")),command);
            var event=message();plugin.features.asyncChat(event);assertFalse(event.isCancelled(),command);
        }
    }
    @Test void realmMembershipLossAndDeletedRealmFallBackToPublic() {
        assertTrue(plugin.realms.create(owner.getUniqueId(),"City","Realm",0).ok());
        Realm realm=plugin.realms.realm("Realm").orElseThrow();
        for(boolean deleted:List.of(false,true)) {
            book.land("City").orElseThrow().members.put(member.getUniqueId(),book.roles().lowest());
            plugin.features.toggleRealmChat(member,realm);drain(member);drain(outsider);
            if(deleted) assertTrue(plugin.realms.delete(owner.getUniqueId(),realm,1,false).ok());
            else assertTrue(book.kick(owner.getUniqueId(),"City",member.getUniqueId(),1).ok());
            var event=message();plugin.features.asyncChat(event);server.getScheduler().performOneTick();
            assertTrue(messages(member).stream().anyMatch(s->s.contains("realm chat is off.")));
            assertTrue(messages(outsider).stream().anyMatch(s->s.contains("still here")));
            var next=message();plugin.features.asyncChat(next);assertFalse(next.isCancelled());
        }
    }
}
