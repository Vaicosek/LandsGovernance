package dev.abex.gov.core;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class DepotTest {
    UUID owner = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID(), buyer = UUID.randomUUID();
    GovData data; Depot depot; ShopService shops; Shop shop; Land city;
    Phase1Test.FakeEconomy money; Map<String, Integer> inventory;
    @BeforeEach void setup() {
        data = new GovData();
        LandBook book = new LandBook(data, Phase1Test.roles(), new ClaimSettings(3, 0));
        book.create(owner, "City", new Spot("world", 1, 64, 1, 0, 0), 0); city = book.land("City").orElseThrow();
        money = new Phase1Test.FakeEconomy(); money.deposit(buyer, 100);
        shops = new ShopService(data, book, money);
        assertTrue(shops.create(owner, "world:1:64:1", new ChunkPos("world", 0, 0), "HONEYCOMB", 3, 0.05, -1, true, 0).ok());
        shop = data.shops.get("world:1:64:1");
        depot = new Depot(); depot.key = "world:2:64:1"; depot.city = "City"; depot.creator = owner;
        data.depots.put(depot.key, depot); shop.depot = depot.key;
        inventory = new HashMap<>();
    }
    void add(UUID supplier, String item, int n) { depot.deposit(supplier, item, "HONEYCOMB", n); inventory.merge(item, n, Integer::sum); }
    Result buy(int own) { return buy(buyer, own); }
    Result buy(UUID customer, int own) {
        return shops.buyFromDepot(customer, shop.key, 1, own, () -> new HashMap<>(inventory), plan -> {
            for (var e : plan) { int n = inventory.get(e.item()) - e.count(); if (n == 0) inventory.remove(e.item()); else inventory.put(e.item(), n); }
        }, 0.7);
    }
    @Test void depotSalePaysTheCityShopFeeLikeAPersonalShop() {
        shops.setSaleFee(0.01); shop.buy = 10; shop.city = null;
        add(owner, "plain", 3);
        double before = city.balance;
        assertTrue(buy(3).ok());
        assertEquals(before + 0.10, city.balance, 1e-9, "1% of 10 goes to the city treasury");
        long paid = data.depotCredits.stream().mapToLong(Depot.Credit::cents).sum();
        assertEquals(990, paid, "everyone else shares the rest");
        assertTrue(data.depotPayouts.get(owner).stream().anyMatch(p -> p.role().equals("owner") && p.qty() == 3), "payout ring records the owner credit");
    }
    @Test void fifoAndSupplierOnlyTakeBack() {
        add(a, "enchanted", 2); add(b, "plain", 3); add(a, "enchanted", 4);
        assertFalse(depot.takeBack(b, "enchanted", 1)); assertFalse(depot.takeBack(a, "enchanted", 7));
        assertEquals(List.of(new Depot.Entry(a,"enchanted","HONEYCOMB",2),new Depot.Entry(b,"plain","HONEYCOMB",1)), depot.plan("honeycomb",3));
        assertTrue(depot.takeBack(a,"enchanted",3)); assertEquals(3,depot.owned(a,"enchanted"));
        assertEquals(b,depot.plan("HONEYCOMB",1).getFirst().supplier());
        assertNull(depot.plan("HONEYCOMB",7));
    }
    @Test void splitConservesEveryCentAcrossPricesSharesAndMixedStock() {
        for (int cents = 1; cents <= 100; cents++) for (double share : new double[]{0,0.1,0.7,1}) for (int own=0;own<=3;own++) {
            var entries = new ArrayList<Depot.Entry>();
            for (int i=own;i<3;i++) entries.add(new Depot.Entry(i%2==0?a:b,"item","HONEYCOMB",1));
            var split=Depot.split(entries,cents/100.0,3,share,owner);
            assertEquals(cents,split.stream().mapToLong(Depot.Credit::cents).sum());
            assertTrue(split.stream().allMatch(c->c.cents()>=0));
        }
        var split=Depot.split(List.of(new Depot.Entry(a,"x","HONEYCOMB",1),new Depot.Entry(b,"y","HONEYCOMB",2)),0.05,3,0.7,owner);
        assertEquals(List.of(1L,3L,1L),split.stream().map(Depot.Credit::cents).toList());
    }
    @Test void mismatchAndUnloadedNeverChargeOrMove() {
        add(a,"x",3); inventory.put("x",2);
        assertFalse(buy(0).ok()); assertEquals(100,money.balance(buyer)); assertEquals(3,depot.owned(a,"x"));
        assertFalse(shops.buyFromDepot(buyer,shop.key,1,0,()->null,p->fail("Must not move"),0.7).ok());
        inventory.put("x",4); assertFalse(buy(0).ok());
        assertTrue(data.depotCredits.isEmpty()); assertTrue(data.sales.isEmpty());
    }
    @Test void salePaysFifoAndOwnerExactlyOnce() {
        add(a,"x",1); add(b,"y",2);
        assertTrue(buy(0).ok()); assertTrue(inventory.isEmpty()); assertTrue(depot.entries.isEmpty());
        assertEquals(0.01,city.balance); shops.payDepotCredits(); shops.payDepotCredits();
        assertEquals(0.01,money.balance(a)); assertEquals(0.03,money.balance(b));
        assertEquals(99.95,money.balance(buyer)); assertEquals(2,data.depotNotices.size());
    }
    @Test void ownStockGetsFullShareAndOnlyMissingUnitsUseDepot() {
        add(a,"x",3); assertTrue(buy(2).ok()); shops.payDepotCredits();
        assertEquals(2,depot.owned(a,"x")); assertEquals(0.01,money.balance(a)); assertEquals(0.04,city.balance);
    }
    @Test void ledgerLinksCreditsAndOfflineNoticePersist(@TempDir Path dir) throws Exception {
        add(a,"enchanted",5); assertTrue(buy(0).ok());
        JsonStore store=new JsonStore(dir.resolve("data.json")); store.save(data); GovData loaded=store.load();
        assertEquals(2,loaded.depots.get(depot.key).owned(a,"enchanted"));
        assertEquals(depot.key,loaded.shops.get(shop.key).depot); assertEquals(data.depotCredits,loaded.depotCredits);
        shops.payDepotCredits(); store.save(data); assertEquals(data.depotNotices,store.load().depotNotices);
    }
    @Test void failedSupplierCreditRemainsOwedUntilRetry() {
        add(a,"x",3); assertTrue(buy(0).ok());
        EconomyPort failing=new EconomyPort(){ public double balance(UUID id){return money.balance(id);} public boolean withdraw(UUID id,double n){return money.withdraw(id,n);} public void deposit(UUID id,double n){throw new IllegalStateException("down");}};
        var blocked=new ShopService(data,new LandBook(data,Phase1Test.roles(),new ClaimSettings(3,0)),failing);
        blocked.payDepotCredits(); assertFalse(data.depotCredits.isEmpty()); assertEquals(0,money.balance(a));
        shops.payDepotCredits(); assertTrue(data.depotCredits.isEmpty()); assertEquals(0.04,money.balance(a));
    }
    @Test void failedInventoryCommitRefundsWithoutConsumingOrCreatingCredits() {
        add(a,"x",3);
        assertFalse(shops.buyFromDepot(buyer,shop.key,1,0,()->new HashMap<>(inventory),p->{throw new IllegalStateException("cannot move");},0.7).ok());
        assertEquals(100,money.balance(buyer)); assertEquals(3,depot.owned(a,"x")); assertTrue(data.depotCredits.isEmpty()); assertTrue(data.sales.isEmpty());
    }
    @Test void staleCityLinkAndInsufficientFundsRefuseBeforeMovingStock() {
        add(a,"x",3); depot.city="Other"; assertFalse(buy(0).ok()); depot.city="City";
        money.withdraw(buyer,100); assertFalse(buy(0).ok());
        assertEquals(3,depot.owned(a,"x")); assertTrue(data.sales.isEmpty());
    }
    @Test void fiftyRacingBuyersCannotOversell() throws Exception {
        add(a,"x",30); AtomicInteger bought=new AtomicInteger(); CountDownLatch start=new CountDownLatch(1);
        List<UUID> customers=new ArrayList<>();
        for(int i=0;i<50;i++){UUID id=UUID.randomUUID();customers.add(id);money.deposit(id,1);}
        ExecutorService pool=Executors.newFixedThreadPool(50);
        try {
            List<Future<?>> jobs=new ArrayList<>();
            for(UUID customer:customers) jobs.add(pool.submit(()->{try{start.await();if(buy(customer,0).ok())bought.incrementAndGet();}catch(InterruptedException ex){throw new RuntimeException(ex);}}));
            start.countDown(); for(var job:jobs)job.get(10,TimeUnit.SECONDS);
        } finally {pool.shutdownNow();}
        assertEquals(10,bought.get()); assertTrue(inventory.isEmpty()); assertTrue(depot.entries.isEmpty());
        assertEquals(10,data.sales.size()); shops.payDepotCredits();
        assertEquals(0.4,money.balance(a),0.000001); assertEquals(0.1,city.balance,0.000001);
        assertEquals(49.5,customers.stream().mapToDouble(money::balance).sum(),0.000001);
    }
}
