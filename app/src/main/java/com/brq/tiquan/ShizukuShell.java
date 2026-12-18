package com.brq.tiquan;

import android.os.IBinder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Shizuku 执行层。
 *
 * 以已验证可用的 BRQ-RootAssist-Shizuku 工程为基准：
 *  - 13.1.5 起 newProcess(String[],String[],String) 是 private，必须用
 *    Shizuku.class.getDeclaredMethod(...) + setAccessible(true)；
 *    命令参数是 String[]，形态为 {"/system/bin/sh","-c",cmd}。
 *  - 公开的权限检查只有无参 checkSelfPermission()，没有 checkPermission(int)。
 *  - Manifest 的 ShizukuProvider 由 provider AAR 提供，删掉则 getBinder() 恒空。
 *
 * 本类只暴露自己的 Result / Callback，由 PrivShell.conv()/wrap() 做类型转换。
 */
public final class ShizukuShell {

    public interface Callback {
        void onLine(String line);
    }

    /** 权限回调（与 rikka.shizuku.Shizuku.OnRequestPermissionResultListener 签名一致） */
    public interface PermResultListener {
        void onPermissionResult(int requestCode, int grantResult);
    }

    /** 统一结果；用 ok()/code()/out()/err() 访问，避免与 PrivShell.Result 同名冲突 */
    public static final class Result {
        private final boolean ok;
        private final int code;
        private final String out;
        private final String err;

        Result(boolean ok, int code, String out, String err) {
            this.ok = ok;
            this.code = code;
            this.out = out == null ? "" : out;
            this.err = err == null ? "" : err;
        }

        public boolean ok() { return ok; }
        public int code() { return code; }
        public String out() { return out; }
        public String err() { return err; }
    }

    private static final int REQ_PERM = 10001;
    private static final String CLS = "rikka.shizuku.Shizuku";

    private static IBinder cached;
    private static Object permProxy;
    private static Object binderProxy;

    private ShizukuShell() { }

    // ---------- 连接与权限 ----------

    public static boolean pingBinderCompat() {
        try {
            Boolean p = (Boolean) Reflect.callStatic(CLS, "pingBinder");
            if (p != null && p.booleanValue()) {
                try {
                    Object b = Reflect.callStatic(CLS, "getBinder");
                    if (b instanceof IBinder) cached = (IBinder) b;
                } catch (Throwable ignored) { }
                return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean checkPermissionCompat() {
        try {
            // 官方 API：int checkSelfPermission()，返回 PERMISSION_GRANTED(0)/DENIED(-1)
            Integer r = (Integer) Reflect.callStatic(CLS, "checkSelfPermission");
            return r != null && r.intValue() == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void requestPermissionCompat() {
        try {
            Reflect.callStaticVoid(CLS, "requestPermission",
                    new Class[]{int.class}, new Object[]{Integer.valueOf(REQ_PERM)});
        } catch (Throwable ignored) { }
    }

    /** 同一个进程只注册一次代理，避免每次点授权都往 Shizuku 的静态 List 里塞一个 */
    public static void addPermListener(final PermResultListener l) {
        if (l == null || permProxy != null) return;
        try {
            Class<?> iface = Reflect.cls(CLS + "$OnRequestPermissionResultListener");
            if (iface == null) return;
            Object proxy = Reflect.proxy(CLS + "$OnRequestPermissionResultListener",
                    new Reflect.Inv() {
                        @Override public Object invoke(String m, Object[] a) {
                            if ("onRequestPermissionResult".equals(m) && a != null && a.length >= 2) {
                                l.onPermissionResult(asInt(a[0]), asInt(a[1]));
                            }
                            return null;
                        }
                    });
            Reflect.callStaticVoid(CLS, "addRequestPermissionResultListener",
                    new Class[]{iface}, new Object[]{proxy});
            permProxy = proxy;
        } catch (Throwable ignored) { }
    }

    public static void removePermListener(PermResultListener l) {
        if (permProxy == null) return;
        try {
            Class<?> iface = Reflect.cls(CLS + "$OnRequestPermissionResultListener");
            if (iface != null) {
                Reflect.callStaticVoid(CLS, "removeRequestPermissionResultListener",
                        new Class[]{iface}, new Object[]{permProxy});
            }
        } catch (Throwable ignored) { }
        permProxy = null;
    }

    public static void addBinderListenerCompat(final Runnable onConnected) {
        if (binderProxy != null) return;
        try {
            Class<?> iface = Reflect.cls(CLS + "$OnBinderReceivedListener");
            if (iface == null) return;
            Object proxy = Reflect.proxy(CLS + "$OnBinderReceivedListener",
                    new Reflect.Inv() {
                        @Override public Object invoke(String m, Object[] a) {
                            if (onConnected != null) onConnected.run();
                            return null;
                        }
                    });
            Reflect.callStaticVoid(CLS, "addBinderReceivedListenerSticky",
                    new Class[]{iface}, new Object[]{proxy});
            binderProxy = proxy;
        } catch (Throwable ignored) { }
    }

    public static void removeBinderListenerCompat(Runnable r) {
        if (binderProxy == null) return;
        try {
            Class<?> iface = Reflect.cls(CLS + "$OnBinderReceivedListener");
            if (iface != null) {
                Reflect.callStaticVoid(CLS, "removeBinderReceivedListener",
                        new Class[]{iface}, new Object[]{binderProxy});
            }
        } catch (Throwable ignored) { }
        binderProxy = null;
    }

    // ---------- 进程创建（照旧版可用实现） ----------

    /**
     * 13.1.5 把 newProcess 收成 private，但 Shizuku.class 在 App 自己的 dex 里，
     * 反射私有成员不受 hidden-API 限制；返回类型仍是 Process 子类。
     */
    private static Process openProcess(String cmd) throws Exception {
        Method m = Class.forName(CLS).getDeclaredMethod("newProcess",
                String[].class, String[].class, String.class);
        m.setAccessible(true);
        Object p = m.invoke(null,
                new Object[]{new String[]{"/system/bin/sh", "-c", cmd}, null, null});
        if (p == null) {
            throw new IllegalStateException(
                    "Shizuku 服务端返回 null remote process；请重启 Shizuku 服务并重新授权本应用");
        }
        return (Process) p;
    }

    /** 供 ShizukuBinder 兜底通道复用 */
    static Object newProcessRaw(String cmd) {
        try { return openProcess(cmd); } catch (Throwable t) { return null; }
    }

    /** 供 ShizukuBinder 直连通道读缓存 binder */
    static IBinder peekCached() { return cached; }

    // ---------- 执行 ----------

    public static Result runCompat(String cmd, long timeoutMs) {
        ExecutorService ex = Executors.newFixedThreadPool(3);
        Process p = null;
        try {
            p = openProcess(cmd);
            final Process fp = p;
            Future<String> fo = ex.submit(new Callable<String>() {
                @Override public String call() throws Exception { return readAll0(fp.getInputStream()); }
            });
            Future<String> fe = ex.submit(new Callable<String>() {
                @Override public String call() throws Exception { return readAll0(fp.getErrorStream()); }
            });
            Future<Integer> fc = ex.submit(new Callable<Integer>() {
                @Override public Integer call() throws Exception { return Integer.valueOf(fp.waitFor()); }
            });
            long t = timeoutMs > 0 ? timeoutMs : 60000L;
            String out = fo.get(t, TimeUnit.MILLISECONDS);
            String err = fe.get(t, TimeUnit.MILLISECONDS);
            int c = fc.get(t, TimeUnit.MILLISECONDS).intValue();
            return new Result(c == 0, c, out, err);
        } catch (Throwable t) {
            // 反射调用里真实异常被包在 InvocationTargetException 中，
            // 只打 t.getMessage() 会显示成无意义的类名，必须展开 cause
            Throwable cause = t;
            if (t instanceof java.lang.reflect.InvocationTargetException) {
                Throwable c = ((java.lang.reflect.InvocationTargetException) t).getTargetException();
                if (c != null) cause = c;
            }
            String m = cause.getMessage();
            return new Result(false, -1, "", m == null ? cause.toString() : m);
        } finally {
            if (p != null) { try { p.destroy(); } catch (Throwable ignored) { } }
            ex.shutdownNow();
        }
    }

    public static Result runLinesCompat(String cmd, final Callback cb, long timeoutMs) {
        ExecutorService ex = Executors.newFixedThreadPool(2);
        Process p = null;
        try {
            p = openProcess(cmd);
            final Process fp = p;
            // stdout 边读边回调；stderr 并行读，避免管道写满互相死锁
            Future<String> fo = ex.submit(new Callable<String>() {
                @Override public String call() throws Exception { return pump(fp.getInputStream(), cb); }
            });
            Future<String> fe = ex.submit(new Callable<String>() {
                @Override public String call() throws Exception { return readAll0(fp.getErrorStream()); }
            });
            long t = timeoutMs > 0 ? timeoutMs : 60000L;
            String out = fo.get(t, TimeUnit.MILLISECONDS);
            String err = fe.get(t, TimeUnit.MILLISECONDS);
            int c = fp.waitFor();
            return new Result(c == 0, c, out, err);
        } catch (Throwable t) {
            String m = t.getMessage();
            return new Result(false, -1, "", m == null ? t.toString() : m);
        } finally {
            if (p != null) { try { p.destroy(); } catch (Throwable ignored) { } }
            ex.shutdownNow();
        }
    }

    public static Result putCompat(String path, String content) {
        Process p = null;
        try {
            p = openProcess("cat > " + path);
            OutputStream os = p.getOutputStream();
            os.write(content.getBytes("UTF-8"));
            os.flush();
            os.close();
            String err = readAll0(p.getErrorStream());
            int c = p.waitFor();
            return new Result(c == 0, c, "", err);
        } catch (Throwable t) {
            String m = t.getMessage();
            return new Result(false, -1, "", m == null ? t.toString() : m);
        } finally {
            if (p != null) { try { p.destroy(); } catch (Throwable ignored) { } }
        }
    }

    // ---------- 流读取 ----------

    private static String readAll0(InputStream in) {
        if (in == null) return "";
        StringBuilder b = new StringBuilder();
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(in, "UTF-8"), 2048);
            char[] buf = new char[1024];
            int n;
            while ((n = br.read(buf)) > 0) b.append(buf, 0, n);
        } catch (IOException ignored) {
        } finally {
            closeQuietly(br);
            closeQuietly(in);
        }
        return b.toString();
    }

    private static String pump(InputStream in, Callback cb) {
        if (in == null) return "";
        StringBuilder b = new StringBuilder();
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(in, "UTF-8"), 2048);
            String l;
            while ((l = br.readLine()) != null) {
                b.append(l).append('\n');
                if (cb != null) cb.onLine(l);
            }
        } catch (IOException ignored) {
        } finally {
            closeQuietly(br);
            closeQuietly(in);
        }
        return b.toString();
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) { try { c.close(); } catch (IOException ignored) { } }
    }

    private static int asInt(Object o) {
        if (o instanceof Integer) return ((Integer) o).intValue();
        return -1;
    }
}
