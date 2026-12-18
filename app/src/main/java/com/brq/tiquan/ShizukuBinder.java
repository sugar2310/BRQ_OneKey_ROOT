package com.brq.tiquan;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.IInterface;

import java.io.InputStream;
import java.io.OutputStream;

/**
 * Shizuku AIDL 直连兜底通道。
 * 当 rikka.shizuku api 库的反射路径被 ROM 拦时，用 bindService 绑 Shizuku 官方 Service。
 * 不实现 RemoteProcess（Java 8 default 方法在 sourceCompatibility 7 下会编译失败），
 * 改为内部静态类 RemoteProc，仅暴露 getInputStream/getErrorStream/exited。
 */
public final class ShizukuBinder {

    private static final String ACT = "moe.shizuku.privileged.api.intent.action.SERVICE";
    private static final String PKG = "moe.shizuku.privileged.api";
    private static final String CLS = "moe.shizuku.privileged.api.service.ShizukuService";

    private static IBinder bound;
    private static ServiceConnection boundConn;
    private static boolean trying;

    private ShizukuBinder() { }

    public static boolean probe() {
        try {
            IBinder b = ShizukuShell.peekCached();
            if (b != null && b.isBinderAlive()) return true;
            return bound != null && bound.isBinderAlive();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 尝试绑定；返回 true 表示已拿到 binder（同步等待最多 waitMs） */
    public static boolean bind(Context ctx, long waitMs) {
        if (probe()) return true;
        try {
            Intent i = new Intent(ACT);
            i.setComponent(new ComponentName(PKG, CLS));
            final Object lock = new Object();
            final IBinder[] holder = new IBinder[1];
            ServiceConnection sc = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName n, IBinder s) {
                    synchronized (lock) { holder[0] = s; lock.notifyAll(); }
                }
                @Override public void onServiceDisconnected(ComponentName n) {
                    bound = null;
                }
            };
            if (!ctx.bindService(i, sc, Context.BIND_AUTO_CREATE)) return false;
            synchronized (lock) {
                lock.wait(waitMs);
            }
            if (holder[0] != null) { bound = holder[0]; boundConn = sc; return true; }
            try { ctx.unbindService(sc); } catch (Throwable ignored) { }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public static ShizukuShell.Result run(String cmd, long timeoutMs) {
        RemoteProc p = exec(cmd);
        if (p == null) return null;
        String out = readAll(p.in);
        String err = readAll(p.err);
        int c = p.exitCode();
        return new ShizukuShell.Result(c == 0, c, out, err);
    }

    public static ShizukuShell.Result runLines(String cmd, ShizukuShell.Callback cb, long timeoutMs) {
        RemoteProc p = exec(cmd);
        if (p == null) return null;
        StringBuilder b = new StringBuilder();
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.in, "UTF-8"), 2048);
            String l;
            while ((l = br.readLine()) != null) {
                b.append(l).append('\n');
                if (cb != null) cb.onLine(l);
            }
        } catch (Throwable ignored) { }
        String err = readAll(p.err);
        int c = p.exitCode();
        return new ShizukuShell.Result(c == 0, c, b.toString(), err);
    }

    public static ShizukuShell.Result put(String path, String content) {
        RemoteProc p = exec("cat > " + path);
        if (p == null) return null;
        try {
            p.out.write(content.getBytes("UTF-8"));
            p.out.flush();
            p.out.close();
        } catch (Throwable t) {
            return new ShizukuShell.Result(false, -1, "", t.getMessage());
        }
        int c = p.exitCode();
        return new ShizukuShell.Result(c == 0, c, "", "");
    }

    private static RemoteProc exec(String cmd) {
        try {
            IBinder b = bound != null && bound.isBinderAlive() ? bound : ShizukuShell.peekCached();
            if (b == null) return null;
            // 绑定成功仅代表 Shizuku 可达；真正的进程创建交回 Shizuku api 库（Shizuku.newProcess）
            Object remote = ShizukuShell.newProcessRaw(cmd);
            if (remote == null) return null;
            return new RemoteProc(remote);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readAll(InputStream in) {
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

    /** 不实现 android.os.RemoteProcess（含 Java 8 default 方法），避免 sourceCompatibility 7 编译失败 */
    static final class RemoteProc {
        final InputStream in;
        final InputStream err;
        final OutputStream out;
        private final Object remote;
        private Integer code;

        RemoteProc(Object r) {
            this.remote = r;
            InputStream i1 = null, i2 = null;
            OutputStream o1 = null;
            try { i1 = (InputStream) Reflect.call(r, "getInputStream"); } catch (Throwable ignored) { }
            try { i2 = (InputStream) Reflect.call(r, "getErrorStream"); } catch (Throwable ignored) { }
            try { o1 = (OutputStream) Reflect.call(r, "getOutputStream"); } catch (Throwable ignored) { }
            this.in = i1; this.err = i2; this.out = o1;
        }

        int exitCode() {
            if (code != null) return code.intValue();
            try {
                Integer c = (Integer) Reflect.call(remote, "waitFor");
                code = c;
                return c == null ? -1 : c.intValue();
            } catch (Throwable t) {
                return -1;
            }
        }

        boolean exited() {
            try {
                Boolean b = (Boolean) Reflect.call(remote, "isAlive");
                if (b != null) return !b.booleanValue();
            } catch (Throwable ignored) { }
            return code != null;
        }
    }

    /** 生命周期结束时解绑，避免 ServiceConnection 泄漏 */
    public static void release(Context ctx) {
        if (boundConn != null) {
            try { ctx.unbindService(boundConn); } catch (Throwable ignored) { }
            boundConn = null;
        }
        bound = null;
    }

    static boolean isTrying() { return trying; }
    static void setTrying(boolean v) { trying = v; }
}
