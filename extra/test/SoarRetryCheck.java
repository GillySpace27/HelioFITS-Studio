package org.helioviewer.jhv.io;

import java.io.IOException;
import java.net.URI;
import java.net.SocketException;
import java.util.concurrent.atomic.AtomicInteger;

import org.json.JSONObject;

/** SoarClient.query asks again after a dropped connection and explains itself when it gives up (feedback #36, #37). */
public class SoarRetryCheck {
    private static int failures = 0;

    private static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok)
            failures++;
    }

    public static void main(String[] args) throws Exception {
        URI uri = new URI("https://example.invalid/tap");
        AtomicInteger calls = new AtomicInteger();
        JSONObject answer = SoarClient.query(uri, u -> {
            if (calls.incrementAndGet() < 3)
                throw new SocketException("Connection reset");
            return new JSONObject().put("data", 1);
        }, 3, 1);
        check(answer.getInt("data") == 1 && calls.get() == 3, "a reset twice, then an answer: 3 calls, answer returned");

        calls.set(0);
        try {
            SoarClient.query(uri, u -> {
                calls.incrementAndGet();
                throw new SocketException("Connection reset");
            }, 3, 1);
            check(false, "gives up with an IOException");
        } catch (IOException e) {
            check(calls.get() == 3, "stops after 3 tries");
            check(e.getMessage().contains("Solar Orbiter Archive") && e.getMessage().contains("Connection reset"),
                    "the message names the archive and keeps the cause: " + e.getMessage());
            check(e.getCause() instanceof SocketException, "the original exception is the cause");
        }
        if (failures > 0)
            System.exit(1);
    }
}
