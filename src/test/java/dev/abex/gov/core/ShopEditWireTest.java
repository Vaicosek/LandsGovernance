package dev.abex.gov.core;

import org.junit.jupiter.api.Test;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Flow;
import java.util.concurrent.CompletableFuture;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

class ShopEditWireTest {
    static String independent(String key, long time, String body) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal((time+"."+body).getBytes(StandardCharsets.UTF_8)));
    }
    @Test void replayAndExpirySurvivePersistedReceipts(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var data = new GovData();
        long now = 1700000000000L;
        String owner = java.util.UUID.randomUUID().toString();
        var edit = new ShopEdits.Edit(java.util.UUID.randomUUID().toString(), "cities", owner, "world:1:2:3", "oak_log", 3, 10, -1, now+60000);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var ack = ShopEdits.apply(data,"cities",edit,now,e -> { calls.incrementAndGet(); return Result.ok("applied"); });
        assertTrue(ack.ok()); assertEquals(1,calls.get());
        var store = new JsonStore(dir.resolve("data.json")); store.save(data);
        assertEquals(ack,ShopEdits.apply(store.load(),"cities",edit,now,e -> { fail("replayed"); return null; }));
        var expired = new ShopEdits.Edit(java.util.UUID.randomUUID().toString(), "cities", owner, edit.shop(), edit.item(), 3, 10, -1, now);
        assertFalse(ShopEdits.apply(data,"cities",expired,now,e -> { fail("expired"); return null; }).ok());
        var invalid = new ShopEdits.Edit(java.util.UUID.randomUUID().toString(), "cities", owner, edit.shop(), edit.item(), 0, Double.NaN, -1, now+60000);
        assertFalse(ShopEdits.apply(data,"cities",invalid,now,e -> { fail("invalid"); return null; }).ok());
    }
    @Test void pollBindsServerAndAckSignsExactPublishedBytes() throws Exception {
        long now=1700000000000L;
        var poll=ShopEdits.poll("https://example.test/api/cities/sale","market","secret","city & one",now);
        assertEquals("GET",poll.method());
        assertEquals("/api/cities/pending",poll.uri().getPath());
        assertEquals("server=city+%26+one",poll.uri().getRawQuery());
        assertEquals("market",poll.headers().firstValue("X-Cities-Market").orElseThrow());
        assertEquals(independent("secret",now,"pending\ncity & one"),poll.headers().firstValue("X-Cities-Signature").orElseThrow());
        var ack=new ShopEdits.Ack("id","cities",false,"Shop owner changed.");
        var request=ShopEdits.ack("https://example.test/api/cities/sale","market","secret",ack,now);
        var bytes=new java.io.ByteArrayOutputStream(); var done=new CompletableFuture<Void>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer b) { byte[] a=new byte[b.remaining()]; b.get(a); bytes.writeBytes(a); }
            public void onError(Throwable t) { done.completeExceptionally(t); }
            public void onComplete() { done.complete(null); }
        });
        done.get(); String body=bytes.toString(StandardCharsets.UTF_8);
        assertEquals(ack.body(),body); assertEquals("POST",request.method());
        assertEquals("/api/cities/edit_ack",request.uri().getPath());
        assertEquals(independent("secret",now,body),request.headers().firstValue("X-Cities-Signature").orElseThrow());
        assertTrue(body.contains("\"ok\":false"));
    }

    @Test void acceptsFiveMinutesBehindButRejectsBeyondBoundary() {
        long now=1700000000000L;
        for(long skew : new long[]{1,299999,300000,300001}) {
            var edit=new ShopEdits.Edit(java.util.UUID.randomUUID().toString(),"cities",java.util.UUID.randomUUID().toString(),"world:1:2:3","oak_log",1,1,-1,now+86400000L+skew);
            assertEquals(skew<=300000,ShopEdits.apply(new GovData(),"cities",edit,now,e->Result.ok("ok")).ok());
        }
    }
    @Test void pendingJsonCarriesItemAndLegacyEditIsRefused() {
        String id=java.util.UUID.randomUUID().toString(), owner=java.util.UUID.randomUUID().toString();
        String json="{\"edits\":[{\"edit_id\":\""+id+"\",\"server\":\"cities\",\"owner_uuid\":\""+owner+"\",\"shop\":\"world:1:2:3\",\"item\":\"oak_log\",\"qty\":1,\"buy\":1,\"sell\":-1,\"expires_ms\":60000}]}";
        assertEquals("oak_log",ShopEdits.parse(json).edits()[0].item());
        var legacy=ShopEdits.parse(json.replace(",\"item\":\"oak_log\"", "")).edits()[0];
        assertFalse(ShopEdits.apply(new GovData(),"cities",legacy,0,e->{fail("Legacy edit applied");return null;}).ok());
    }

}
