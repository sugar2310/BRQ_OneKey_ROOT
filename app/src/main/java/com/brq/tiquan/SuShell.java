package com.brq.tiquan;

import java.io.InputStream;

/** 传统 su 二进制通道。Magisk live（内存态）不落 su 文件，本通道在 live 环境下不可用属正常。 */
public final class SuShell {

    private static Boolean avail;
    private static int uid = -1;

    private SuShell() { }

    public static synchronized boolean available() {
        if (avail != null) return avail.booleanValue();
        String[] paths = {"/system/xbin/su", "/system/bin/su", "/sbin/su",
                          "/system/su", "/data/adb/magisk/su", "/debug_ramdisk/su"};
        for (String p : paths) {
            if (new java.io.File(p).exists()) { avail = Boolean.TRUE; probeUid(); return true; }
        }
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", "command -v su"});
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
            String l = br.readLine();
            p.waitFor();
            avail = Boolean.valueOf(l != null && l.length() > 0);
        } catch (Throwable t) {
            avail = Boolean.FALSE;
        }
        if (avail.booleanValue()) probeUid();
        return avail.booleanValue();
    }

    private static void probeUid() {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id -u"});
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
            String l = br.readLine();
            p.waitFor();
            if (l != null) uid = Integer.parseInt(l.trim());
        } catch (Throwable ignored) { }
    }

    public static int uid() { return uid; }

    public static PrivShell.Result run(String cmd, long timeoutMs) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            String out = slurp(p.getInputStream());
            String err = slurp(p.getErrorStream());
            boolean fin = waitFor(p, timeoutMs);
            int c = p.exitValue();
            PrivShell.Result r = new PrivShell.Result();
            r.ok = (c == 0); r.code = c; r.out = out; r.err = err;
            r.timedOut = !fin; r.chan = PrivShell.Chan.SU;
            return r;
        } catch (Throwable t) {
            return PrivShell.Result.fail(t.getMessage());
        } finally {
            if (p != null) { try { p.destroy(); } catch (Throwable ignored) { } }
        }
    }

    public static PrivShell.Result runLines(String cmd, PrivShell.Callback cb, long timeoutMs) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            StringBuilder b = new StringBuilder();
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream(), "UTF-8"), 2048);
            String l;
            while ((l = br.readLine()) != null) {
                b.append(l).append('\n');
                if (cb != null) cb.onLine(l);
            }
            String err = slurp(p.getErrorStream());
            waitFor(p, timeoutMs);
            int c = p.exitValue();
            PrivShell.Result r = new PrivShell.Result();
            r.ok = (c == 0); r.code = c; r.out = b.toString(); r.err = err;
            r.chan = PrivShell.Chan.SU;
            return r;
        } catch (Throwable t) {
            return PrivShell.Result.fail(t.getMessage());
        } finally {
            if (p != null) { try { p.destroy(); } catch (Throwable ignored) { } }
        }
    }

    public static PrivShell.Result put(String path, String content) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "cat > " + path});
            p.getOutputStream().write(content.getBytes("UTF-8"));
            p.getOutputStream().flush();
            p.getOutputStream().close();
            String err = slurp(p.getErrorStream());
            waitFor(p, 15000L);
            int c = p.exitValue();
            PrivShell.Result r = new PrivShell.Result();
            r.ok = (c == 0); r.code = c; r.err = err; r.chan = PrivShell.Chan.SU;
            return r;
        } catch (Throwable t) {
            return PrivShell.Result.fail(t.getMessage());
        } finally {
            if (p != null) { try { p.destroy(); } catch (Throwable ignored) { } }
        }
    }

    /** 注意：waitFor(long,TimeUnit) 返回 boolean（是否按时结束），不是退出码 */
    private static boolean waitFor(Process p, long ms) {
        try {
            if (p.waitFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)) return true;
            p.destroy();
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Throwable t) {
            // Java 7 以下无 waitFor(long,TimeUnit) 时退回无参版本
            try { p.waitFor(); return true; } catch (Throwable ignored) { return false; }
        }
    }

    private static String slurp(InputStream in) {
        if (in == null) return "";
        StringBuilder b = new StringBuilder();
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, "UTF-8"), 2048);
            char[] buf = new char[1024];
            int n;
            while ((n = br.read(buf)) > 0) b.append(buf, 0, n);
            br.close();
        } catch (Throwable ignored) { }
        return b.toString();
    }
}
