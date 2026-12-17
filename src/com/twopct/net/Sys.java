package com.twopct.net;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.InputStreamReader;

/** Small helpers for reading sysfs files and running shell commands with a timeout. */
final class Sys {
    private Sys() {}

    static final class Result {
        int code = -1;
        String out = "";
        boolean timedOut;
    }

    static volatile Boolean rootCache = null;

    static String read(String path) {
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            String s = r.readLine();
            return s == null ? null : s.replace("\u0000", "").trim();
        } catch (Throwable t) {
            return null;
        }
    }

    static long readLong(String path, long def) {
        String s = read(path);
        if (s == null || s.isEmpty()) return def;
        try {
            long v = Long.parseLong(s);
            return v;
        } catch (Throwable t) {
            return def;
        }
    }

    static Result run(final String[] argv, int timeoutMs) {
        final Result res = new Result();
        try {
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.redirectErrorStream(true);
            final Process p = pb.start();
            final StringBuilder sb = new StringBuilder();
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                        String l;
                        while ((l = r.readLine()) != null) {
                            synchronized (sb) { sb.append(l).append('\n'); }
                        }
                    } catch (Throwable ignored) { }
                }
            });
            t.start();
            t.join(timeoutMs);
            if (t.isAlive()) {
                res.timedOut = true;
                p.destroy();
            } else {
                try { res.code = p.waitFor(); } catch (InterruptedException ignored) { }
            }
            synchronized (sb) { res.out = sb.toString().trim(); }
        } catch (Throwable e) {
            res.out = String.valueOf(e.getMessage());
        }
        return res;
    }

    static Result sh(String cmd, int timeoutMs) {
        return run(new String[]{"/system/bin/sh", "-c", cmd}, timeoutMs);
    }

    static Result su(String cmd, int timeoutMs) {
        return run(new String[]{"su", "-c", cmd}, timeoutMs);
    }

    static boolean hasRoot() {
        Boolean c = rootCache;
        if (c == null) {
            Result r = su("id", 7000);
            c = r.out.contains("uid=0");
            rootCache = c;
        }
        return c;
    }
}
