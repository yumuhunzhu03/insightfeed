package com.yumu.insightfeed.service;

import com.sun.net.httpserver.HttpServer;
import com.yumu.insightfeed.config.FetchProperties;
import org.junit.jupiter.api.Test;
import java.net.*;
import java.io.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

class PinnedFeedTransportTest {
    @Test void pinnedConnectionPreservesHostWithoutRealDns() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var hostSeen=new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/feed", x -> {
            hostSeen.set(x.getRequestHeaders().getFirst("Host"));
            try (var out=x.getResponseBody()) { x.sendResponseHeaders(200,2); out.write(new byte[]{1,2}); }
        });
        server.start();
        try {
            var uri=URI.create("http://nonexistent-test.invalid:"+server.getAddress().getPort()+"/feed");
            var p=new FetchProperties(1000,1000,"test",true,0,1024);
            var target=new FeedUrlValidator.ValidatedTarget(uri,new InetAddress[]{InetAddress.getByName("127.0.0.1")});
            var response=PinnedFeedTransport.get(target,p,1000);
            try(var body=response.body()){assertThat(body.readAllBytes()).containsExactly((byte)1,(byte)2);}
            assertThat(hostSeen.get()).startsWith("nonexistent-test.invalid");
        } finally { server.stop(0); }
    }

    @Test void stalledBodyIsCancelled() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/slow", x -> {
            try (var out=x.getResponseBody()) {
                x.sendResponseHeaders(200, 2);
                out.write(1); out.flush();
                try { Thread.sleep(2500); } catch(InterruptedException e){Thread.currentThread().interrupt();}
                out.write(2);
            } catch(IOException ignored) {}
        });
        server.start();
        long start=System.nanoTime();
        try {
            var uri=URI.create("http://test.invalid:"+server.getAddress().getPort()+"/slow");
            var target=new FeedUrlValidator.ValidatedTarget(uri,new InetAddress[]{InetAddress.getByName("127.0.0.1")});
            var p=new FetchProperties(1000,500,"test",true,0,1024);
            assertThatThrownBy(()-> {
                var r=PinnedFeedTransport.get(target,p,500);
                try(var body=r.body()){body.readAllBytes();}
            }).isInstanceOf(IOException.class);
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)).isLessThan(2000);
        } finally { server.stop(0); }
    }
    @Test void earlyCloseDoesNotDrainLargeSlowResponse() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var release = new CountDownLatch(1);
        server.createContext("/slow-redirect", x -> {
            try (var out=x.getResponseBody()) {
                x.getResponseHeaders().add("Location", "/other");
                x.sendResponseHeaders(302, 100000);
                out.write(1); out.flush();
                release.await(5, TimeUnit.SECONDS);
            } catch(Exception ignored) {}
        });
        server.start();
        try {
            var uri=URI.create("http://test.invalid:"+server.getAddress().getPort()+"/slow-redirect");
            var target=new FeedUrlValidator.ValidatedTarget(uri,new InetAddress[]{InetAddress.getByName("127.0.0.1")});
            var p=new FetchProperties(1000,3000,"test",true,0,1024);
            var response=PinnedFeedTransport.get(target,p,3000);
            long start=System.nanoTime();
            response.body().close();
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)).isLessThan(1500);
        } finally { release.countDown(); server.stop(0); }
    }
}
