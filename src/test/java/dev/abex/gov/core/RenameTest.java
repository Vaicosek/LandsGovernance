package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** /c rename and /c realm rename: a display name over the internal key. */
class RenameTest {
    static final long DAY = 86_400_000L;
    UUID a = UUID.randomUUID(), b = UUID.randomUUID(), member = UUID.randomUUID();
    GovData data; LandBook book; ElectionService cityGov; RealmService realms; RealmsTest.Money money;
    Land alpha, beta; Realm realm;

    @BeforeEach void setup() {
        data = new GovData(); book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(10, 0));
        book.create(a, "Alpha", new Spot("world", 1, 70, 1, 0, 0), 0);
        book.create(b, "Beta", new Spot("world", 1601, 70, 1, 0, 0), 0);
        alpha = book.land("Alpha").orElseThrow(); beta = book.land("Beta").orElseThrow();
        alpha.balance = 1000; beta.balance = 1000; alpha.members.put(member, "Member");
        money = new RealmsTest.Money(); book.setEconomy(money);
        cityGov = new ElectionService(data, new NativeLands(book, UUID::toString, (n, m) -> {}), new Settings(0, 0, false, 1, 1, 14, 2, Set.of("Owner", "Member")));
        for (UUID u : List.of(a, b)) cityGov.setVetted(u, true, "test");
        for (Land l : book.list()) cityGov.sweep(l.name, 0, false);
        realms = new RealmService(data, book, cityGov, money, new RealmSettings(10, 100, 3, 14, 7, 20, 5, 3, 24, true, Set.of(Perm.INTERACT), 5, 2),
                RealmService.defaultRoles(), UUID::toString, (n, m) -> {}, m -> {});
        book.setRealms(realms);
        assertTrue(realms.create(a, "Alpha", "Union", 0).ok()); realm = realms.realm("Union").orElseThrow();
        realm.balance = 1000; alpha.balance = 1000;
    }

    @Test void ownerRenamesCityPaysFromTreasuryAndBothNamesWork() {
        assertTrue(book.rename(a, "Alpha", "Golden Gate", 0, 100, 7 * DAY).ok());
        assertEquals("Golden Gate", alpha.shown());
        assertEquals("Alpha", alpha.name, "the key stays");
        assertEquals(900, alpha.balance, 1e-9);
        assertSame(alpha, book.land("Golden Gate").orElseThrow(), "display name resolves");
        assertSame(alpha, book.land("golden gate").orElseThrow(), "case-insensitive");
        assertSame(alpha, book.land("Alpha").orElseThrow(), "key still resolves");
    }

    @Test void onlyTheOwnerAndNotWithinCooldownOrWithBadNames() {
        assertFalse(book.rename(member, "Alpha", "Nope Town", 0, 100, 7 * DAY).ok());
        assertFalse(book.rename(a, "Alpha", "x", 0, 100, 7 * DAY).ok(), "too short");
        assertFalse(book.rename(a, "Alpha", "<red>Evil</red>", 0, 100, 7 * DAY).ok(), "no markup");
        assertFalse(book.rename(a, "Alpha", "Beta", 0, 100, 7 * DAY).ok(), "another city's key");
        assertTrue(book.rename(a, "Alpha", "Golden Gate", 0, 100, 7 * DAY).ok());
        assertFalse(book.rename(b, "Beta", "golden gate", 1, 100, 7 * DAY).ok(), "another city's display name");
        assertFalse(book.rename(a, "Alpha", "Silver Gate", 3 * DAY, 100, 7 * DAY).ok(), "cooldown");
        assertTrue(book.rename(a, "Alpha", "Silver Gate", 8 * DAY, 100, 7 * DAY).ok());
        assertNull(book.land("Golden Gate").orElse(null), "old display name is free again");
    }

    @Test void treasuryMustCoverTheCostAndRenameBackToKeyIsFree() {
        alpha.balance = 50;
        assertFalse(book.rename(a, "Alpha", "Golden Gate", 0, 100, 7 * DAY).ok());
        assertEquals(50, alpha.balance, 1e-9);
        alpha.balance = 500;
        assertTrue(book.rename(a, "Alpha", "Golden Gate", 0, 100, 0).ok());
        assertTrue(book.rename(a, "Alpha", "Alpha", 0, 100, 0).ok(), "back to the plain name clears the display name");
        assertNull(alpha.displayName);
    }

    @Test void rulerRenamesRealm() {
        assertFalse(realms.rename(b, realm, "Nope Realm", 0, 100, 7 * DAY).ok());
        assertTrue(realms.rename(a, realm, "The Union", 0, 100, 7 * DAY).ok());
        assertEquals("The Union", realm.shown());
        assertEquals("Union", realm.name);
        assertEquals(900, realm.balance, 1e-9);
        assertSame(realm, realms.realm("the union").orElseThrow());
        assertFalse(realms.rename(a, realm, "Other Name", DAY, 100, 7 * DAY).ok(), "cooldown");
    }

    @Test void shownNamesAreReplacedInText() {
        book.rename(a, "Alpha", "Golden Gate", 0, 0, 0);
        realms.rename(a, realm, "The Union", 0, 0, 0);
        assertEquals("Golden Gate belongs to The Union.", Names.display(book, realms, "Alpha belongs to Union."));
        assertEquals("Beta untouched.", Names.display(book, realms, "Beta untouched."));
    }
}
