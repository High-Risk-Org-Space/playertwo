package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import dev.playertwo.core.report.Report;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

class ReportTest {
    @Test
    void takesOutWhatIdentifiesPeopleAndMachines() {
        String in = "Steve_1 joined from 192.168.1.20 (C:\\Users\\Jane Doe\\mc) a@b.org github_pat_abcdefgh12345 https://x.test/k?s=1 at 07:10:11 y=-60 Player Two";
        String out = Report.scrub(in, List.of("Steve_1"));
        assertEquals("player1 joined from <ip> (C:\\Users\\user\\mc) <email> <secret> <url> at 07:10:11 y=-60 Player Two", out);
    }

    @Test
    void keepsOnlyTheModsLinesFromAGameLog() {
        var log = List.of("[chat] <someone> hello", "[x] [playertwo/]: it broke", "java.lang.IllegalStateException: no", "\tat a.B(C.java:1)", "[x] other mod", "\tat d.E(F.java:2)");
        assertEquals("[x] [playertwo/]: it broke\njava.lang.IllegalStateException: no\n\tat a.B(C.java:1)", Report.ownLines(log, 50));
    }

    @Test
    void sendsOnlyToAPrivateRepository() throws Exception {
        var seen = new ArrayList<String>();
        var secret = new boolean[] {true};
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            seen.add(x.getRequestMethod() + " " + x.getRequestURI().getPath() + " " + x.getRequestHeaders().getFirst("Authorization"));
            x.getRequestBody().readAllBytes();
            byte[] reply = ("{\"private\":" + secret[0] + "}").getBytes();
            x.sendResponseHeaders(x.getRequestMethod().equals("PUT") ? 201 : 200, reply.length);
            x.getResponseBody().write(reply);
            x.close();
        });
        server.start();
        try {
            String api = "http://127.0.0.1:" + server.getAddress().getPort();
            byte[] zip = Report.zip(Map.of("report.txt", "hello"));
            assertEquals("report.txt", new ZipInputStream(new ByteArrayInputStream(zip)).getNextEntry().getName());
            assertNull(Report.upload(api, "me/reports", "t0ken", "reports/a.zip", zip));
            assertEquals(List.of("GET /repos/me/reports Bearer t0ken", "PUT /repos/me/reports/contents/reports/a.zip Bearer t0ken"), seen);
            secret[0] = false; seen.clear();
            assertTrue(Report.upload(api, "me/reports", "t0ken", "reports/b.zip", zip).contains("not private"));
            assertEquals(1, seen.size());
        } finally { server.stop(0); }
    }
}
