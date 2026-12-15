package dev.abex.gov.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MoneyInputTest {
    @Test void cityAndEstateRejectFractionalCentsBeforeAnyEconomyCall() {
        var f=new EstatesTest(); f.setup();
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        EconomyPort money=new EconomyPort() {
            public double balance(java.util.UUID id) { calls.incrementAndGet(); return 100; }
            public boolean withdraw(java.util.UUID id,double amount) { calls.incrementAndGet();return true; }
            public void deposit(java.util.UUID id,double amount) { calls.incrementAndGet(); }
        };
        var bank=new Bank(f.book,money); f.city.balance=100;f.estate.balance=100;
        for(double bad:new double[]{0.004,0.005,1.001,0,Double.NaN,Double.POSITIVE_INFINITY}) {
            for(Result result:new Result[]{bank.deposit(f.mayor,"City",bad,0),bank.withdraw(f.mayor,"City",bad,0),
                    bank.estateDeposit(f.owner,"Shop",bad,0),bank.estateWithdraw(f.owner,"Shop",bad,0)}) {
                assertFalse(result.ok()); assertTrue(result.message().contains("1.25"));
            }
        }
        assertEquals(0,calls.get());assertEquals(100,f.city.balance);assertEquals(100,f.estate.balance);
        for(double bad:new double[]{0.004,0.005,1.001}) {
            assertFalse(f.book.tax(f.mayor,"City",bad,100).ok());
            assertFalse(f.book.fee(f.mayor,"City",bad,100).ok());
            assertFalse(f.book.fee(f.owner,"Shop",bad,100).ok());
        }
        assertTrue(f.book.tax(f.mayor,"City",0,100).ok());
        assertTrue(f.book.fee(f.owner,"Shop",0,100).ok());
        assertTrue(bank.deposit(f.mayor,"City",0.01,0).ok());
        assertTrue(bank.withdraw(f.mayor,"City",1.25,0).ok());
    }
    @Test void realmsRejectFractionalCentsAndKeepBalances() {
        var f=new RealmsTest();f.setup(); f.money.deposit(f.a,100); f.realm.balance=100;
        for(double bad:new double[]{0.004,0.005,1.001}) {
            assertFalse(f.realms.deposit(f.a,f.realm,bad,0).ok());
            assertFalse(f.realms.withdraw(f.a,f.realm,bad,0,false).ok());
            assertFalse(f.realms.tax(f.a,f.realm,bad).ok());
            assertFalse(f.realms.fee(f.a,f.realm,bad).ok());
        }
        assertEquals(100,f.realm.balance);assertEquals(100,f.money.balance(f.a));
        assertTrue(f.realms.deposit(f.a,f.realm,0.01,0).ok());
        assertTrue(f.realms.withdraw(f.a,f.realm,1.25,0,false).ok());
    }
}
