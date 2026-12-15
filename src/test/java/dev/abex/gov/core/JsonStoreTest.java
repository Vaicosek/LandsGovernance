package dev.abex.gov.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class JsonStoreTest {
    @TempDir Path dir;

    @Test
    void roundTripsElectionsAndPlayers() throws Exception {
        GovData d = new GovData();
        UUID p = UUID.randomUUID();
        PlayerRecord r = new PlayerRecord();
        r.vetted = true; r.ipHash = "abc";
        d.players.put(p, r);
        Election e = new Election("1", "Land", "Count", 5, 10);
        e.candidates.add(p);
        e.votes.put(p, p);
        d.elections.put(e.id, e);
        d.charters.put("Land", new Charter(Charter.Mode.COUNCIL, 5));

        JsonStore store = new JsonStore(dir.resolve("data.json"));
        store.save(d);
        GovData back = store.load();

        assertTrue(back.players.get(p).vetted);
        assertEquals(p, back.elections.get("1").votes.get(p));
        assertEquals(Election.State.OPEN, back.elections.get("1").state);
        assertEquals(Charter.Mode.COUNCIL, back.charters.get("Land").mode);
    }

    @Test
    void missingFileGivesEmptyData() throws Exception {
        assertTrue(new JsonStore(dir.resolve("none.json")).load().elections.isEmpty());
    }

    @Test void emptyNullMalformedAndUnreadableFilesRefuseWithoutOverwriting() throws Exception {
        Path file=dir.resolve("data.json"); JsonStore store=new JsonStore(file);
        for(String text : new String[]{"", "   ", "null", "{broken"}) {
            java.nio.file.Files.writeString(file,text);
            assertThrows(java.io.IOException.class,store::load);
            assertThrows(java.io.IOException.class,()->store.save(new GovData()));
            assertThrows(java.io.IOException.class,()->store.saveJson(store.snapshot(new GovData())));
            assertEquals(text,java.nio.file.Files.readString(file));
        }
        Path directory=dir.resolve("unreadable.json"); java.nio.file.Files.createDirectory(directory);
        assertThrows(java.io.IOException.class,()->new JsonStore(directory).load());
    }
    @Test void snapshotIsDetachedAndInvalidSnapshotPreservesPrimaryAndBackup() throws Exception {
        Path file = dir.resolve("data.json"), bak = dir.resolve("data.json.bak");
        JsonStore store = new JsonStore(file);
        GovData data = new GovData();
        data.salt = "first"; store.save(data);
        data.salt = "snapshot";
        String json = store.snapshot(data);
        data.salt = "later";
        store.saveJson(json);
        assertEquals("snapshot", store.load().salt);
        assertEquals("first", new JsonStore(bak).load().salt);
        assertThrows(java.io.IOException.class, () -> store.saveJson("{broken"));
        assertEquals("snapshot", store.load().salt);
        assertEquals("first", new JsonStore(bak).load().salt);
    }

    @Test void backupKeepsExactlyThePreviousGoodGeneration() throws Exception {
        Path file=dir.resolve("data.json"), bak=dir.resolve("data.json.bak");
        JsonStore store=new JsonStore(file); GovData data=new GovData();
        data.salt="first"; store.save(data);
        data.salt="second"; store.save(data);
        assertEquals("first",new JsonStore(bak).load().salt);
        data.salt="third"; store.save(data);
        assertEquals("second",new JsonStore(bak).load().salt);
        assertEquals("third",store.load().salt);
        java.nio.file.Files.writeString(file,"");
        assertThrows(java.io.IOException.class,()->store.save(data));
        assertEquals("second",new JsonStore(bak).load().salt);
    }

}
