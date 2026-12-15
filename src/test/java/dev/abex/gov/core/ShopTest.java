package dev.abex.gov.core;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class ShopTest {
 UUID mayor=UUID.randomUUID(), member=UUID.randomUUID(), seller=UUID.randomUUID(), buyer=UUID.randomUUID();
 GovData data; LandBook book; Land city; Phase1Test.FakeEconomy money; ShopService shops;
 Spot spot(int x) { return new Spot("world",x*16+1,70,1,0,0); }
 ChunkPos inCity=spot(0).chunk(), wild=spot(9).chunk();
 @BeforeEach void setup() {
  data=new GovData(); book=new LandBook(data,Phase1Test.roles(),new ClaimSettings(3,0));
  book.create(mayor,"City",spot(0),0); city=book.land("City").orElseThrow();
  book.invite(mayor,"City",member,0); book.join(member,"City",0);
  money=new Phase1Test.FakeEconomy(); book.setEconomy(money);
  shops=new ShopService(data,book,money);
  money.deposit(buyer,100); money.deposit(seller,100);
 }
 @Test void adminTradesOnlyTouchCustomerAndPersist(@TempDir Path dir) throws Exception {
  String key="world:1:64:1";
  assertFalse(shops.create(seller,key,inCity,"gold_ingot",5,20,15,false,true,false,0).ok());
  assertTrue(data.shops.isEmpty());
  assertTrue(shops.create(mayor,key,inCity,"gold_ingot",5,20,15,false,true,true,0).ok());
  Shop admin=data.shops.get(key); assertNull(admin.owner); assertNull(admin.city);
  EconomyPort customerOnly=new EconomyPort() {
   public double balance(UUID id) { assertEquals(buyer,id); return money.balance(id); }
   public boolean withdraw(UUID id,double amount) { assertEquals(buyer,id); return money.withdraw(id,amount); }
   public void deposit(UUID id,double amount) { assertEquals(buyer,id); money.deposit(id,amount); }
  };
  ShopService service=new ShopService(data,book,customerOnly);
  for(int i=0;i<100;i++) assertTrue(service.sell(buyer,key,0).ok());
  assertEquals(1600,money.balance(buyer));
  assertTrue(service.buy(buyer,key,0).ok()); assertEquals(1580,money.balance(buyer));
  assertEquals(0,city.balance); assertTrue(city.ledger.isEmpty()); assertEquals(100,money.balance(seller));
  assertFalse(service.canAccess(mayor,key)); assertFalse(service.remove(mayor,key).ok());
  assertTrue(service.of(mayor).isEmpty()); assertTrue(service.salesOf(mayor).isEmpty());
  Sale sale=data.sales.get(0); assertNull(sale.owner());
  assertTrue(SaleFeed.body(sale,"test","ignored","Buyer").contains("\"owner_name\":\"SERVER\""));
  assertTrue(SaleFeed.body(sale,"test","ignored","Buyer").contains("00000000-0000-0000-0000-000000000000"));
  assertTrue(ShopLog.line(sale,"Buyer",0,java.time.ZoneOffset.UTC).contains("SERVER"));
  JsonStore store=new JsonStore(dir.resolve("data.json")); store.save(data);
  GovData loaded=store.load(); assertTrue(loaded.shops.get(key).admin());
  assertTrue(new ShopService(loaded,book,customerOnly).sell(buyer,key,1).ok());
  assertEquals(1595,money.balance(buyer));
 }
 @Test void playerShopBuyAndSellMoveMoney() {
  assertTrue(shops.create(seller,"world:300:64:5",wild,"diamond",2,10,4,false,0).ok());
  assertTrue(shops.buy(buyer,"world:300:64:5",0).ok());
  assertEquals(90,money.balance(buyer)); assertEquals(110,money.balance(seller));
  assertTrue(shops.sell(buyer,"world:300:64:5",0).ok());
  assertEquals(94,money.balance(buyer)); assertEquals(106,money.balance(seller));
 }
 @Test void cityShopUsesTreasury() {
  assertFalse(shops.create(member,"world:1:64:1",inCity,"bread",1,5,2,true,0).ok(), "members without BANK can't open a city shop");
  assertTrue(shops.create(mayor,"world:1:64:1",inCity,"bread",1,5,2,true,0).ok());
  assertTrue(shops.buy(buyer,"world:1:64:1",0).ok());
  assertEquals(5,city.balance); assertEquals(95,money.balance(buyer));
  assertTrue(shops.sell(buyer,"world:1:64:1",0).ok());
  assertEquals(3,city.balance); assertEquals(97,money.balance(buyer));
  assertEquals("Shop sale",city.ledger.get(0).reason());
 }
 @Test void cityShopCannotOverdrawTreasury() {
  shops.create(mayor,"world:1:64:1",inCity,"bread",1,5,8,true,0);
  assertFalse(shops.sell(buyer,"world:1:64:1",0).ok());
  assertEquals(0,city.balance); assertEquals(100,money.balance(buyer));
 }
 @Test void ownerShopCannotPayWithoutFunds() {
  shops.create(seller,"world:300:64:5",wild,"diamond",1,10,150,false,0);
  assertFalse(shops.sell(buyer,"world:300:64:5",0).ok());
  assertEquals(100,money.balance(buyer)); assertEquals(100,money.balance(seller));
 }
 @Test void buyerWithoutMoneyIsRefused() {
  shops.create(seller,"world:300:64:5",wild,"diamond",1,500,-1,false,0);
  assertFalse(shops.buy(buyer,"world:300:64:5",0).ok());
  assertFalse(shops.sell(buyer,"world:300:64:5",0).ok(), "no sell price set");
  assertEquals(100,money.balance(buyer)); assertEquals(100,money.balance(seller));
 }
 @Test void failedPayoutRefundsBuyer() {
  shops.create(seller,"world:300:64:5",wild,"diamond",1,10,-1,false,0);
  EconomyPort broken=new EconomyPort(){
   public double balance(UUID w){return money.balance(w);} public boolean withdraw(UUID w,double a){return money.withdraw(w,a);}
   public void deposit(UUID w,double a){if(w.equals(seller))throw new IllegalStateException("down");money.deposit(w,a);}};
  ShopService s=new ShopService(data,book,broken);
  assertFalse(s.buy(buyer,"world:300:64:5",0).ok());
  assertEquals(100,money.balance(buyer)); assertEquals(100,money.balance(seller));
 }
 @Test void invalidShopsAreRefused() {
  assertFalse(shops.create(seller,"world:300:64:5",wild,"diamond",0,10,4,false,0).ok());
  assertFalse(shops.create(seller,"world:300:64:5",wild,"diamond",1,-1,-1,false,0).ok(), "needs a buy or sell price");
  assertFalse(shops.create(seller,"world:300:64:5",wild,"diamond",1,Double.NaN,4,false,0).ok());
  assertFalse(shops.create(seller,"world:1:64:1",inCity,"diamond",1,10,4,false,0).ok(), "outsiders can't open shops in a city");
  assertFalse(shops.create(seller,"world:300:64:5",wild,"diamond",1,10,4,true,0).ok(), "city shop needs a city");
  assertTrue(shops.create(seller,"world:300:64:5",wild,"diamond",1,10,4,false,0).ok());
  assertFalse(shops.create(buyer,"world:300:64:5",wild,"diamond",1,10,4,false,0).ok(), "already a shop");
 }
 @Test void ownerCannotTradeWithOwnShopAndOnlyOwnerAccesses() {
  shops.create(seller,"world:300:64:5",wild,"diamond",1,10,4,false,0);
  assertFalse(shops.buy(seller,"world:300:64:5",0).ok());
  assertTrue(shops.canAccess(seller,"world:300:64:5")); assertFalse(shops.canAccess(buyer,"world:300:64:5"));
  assertFalse(shops.remove(buyer,"world:300:64:5").ok());
  assertTrue(shops.remove(seller,"world:300:64:5").ok()); assertTrue(shops.at("world:300:64:5").isEmpty());
 }
 @Test void cityShopAccessFollowsBankAndFallsBackToCreator() {
  shops.create(mayor,"world:1:64:1",inCity,"bread",1,5,2,true,0);
  assertTrue(shops.canAccess(mayor,"world:1:64:1")); assertFalse(shops.canAccess(member,"world:1:64:1"));
  book.adminDelete("City",0);
  assertTrue(shops.canAccess(mayor,"world:1:64:1"), "creator keeps the chest when the city is gone");
  assertFalse(shops.buy(buyer,"world:1:64:1",0).ok(), "a shop of a deleted city stops trading");
 }
 @Test void bannedPlayerCannotTradeInCity() {
  shops.create(mayor,"world:1:64:1",inCity,"bread",1,5,2,true,0);
  assertTrue(book.ban(mayor,"City",buyer,0).ok());
  assertFalse(shops.buy(buyer,"world:1:64:1",0).ok());
 }
 @Test void shopsSurviveSaveAndLoad(@TempDir Path dir) throws Exception {
  shops.create(seller,"world:300:64:5",wild,"diamond",2,10,4,false,0);
  JsonStore store=new JsonStore(dir.resolve("d.json")); store.save(data);
  Shop s=store.load().shops.get("world:300:64:5");
  assertEquals(seller,s.owner); assertEquals("diamond",s.item); assertEquals(2,s.qty); assertEquals(10,s.buy); assertEquals(4,s.sell);
 }

 @Test void fractionalCentCreationAndSavedLegacyPricesCannotMoveMoney(@TempDir Path dir) throws Exception {
  String key="world:1:64:1";
  for(double bad:new double[]{0,0.004,0.005,1.001}) {
   assertFalse(shops.create(mayor,key,inCity,"bread",1,bad,1,true,0).ok());
   assertFalse(shops.create(mayor,key,inCity,"bread",1,1,bad,true,0).ok());
  }
  assertTrue(shops.create(mayor,key,inCity,"bread",1,1,1,true,0).ok());
  city.balance=100;
  Shop shop=data.shops.get(key); shop.buy=0.004; shop.sell=0.005;
  JsonStore store=new JsonStore(dir.resolve("data.json")); store.save(data);
  GovData loaded=store.load(); var restoredBook=new LandBook(loaded,Phase1Test.roles(),new ClaimSettings(3,0));
  var restored=new ShopService(loaded,restoredBook,money);
  assertFalse(restored.buy(buyer,key,0).ok()); assertFalse(restored.sell(buyer,key,0).ok());
  assertEquals(100,money.balance(buyer)); assertEquals(100,restoredBook.land("City").orElseThrow().balance);
  assertTrue(loaded.sales.isEmpty());
 }

}
