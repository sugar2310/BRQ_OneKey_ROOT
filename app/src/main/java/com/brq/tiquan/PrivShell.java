package com.brq.tiquan;

/**
 * 特权通道统一门面。
 * 通道优先级（用户机器为鸿蒙+Magisk live，无 su 二进制）：
 *   1) SHIZUKU —— 官方 api 库（ShizukuBinder 已由 ShizukuProvider 注入，可直连）
 *   2) AIDL    —— 自 bindService 兜底（反射/ServiceManager 被 ROM 拦时用）
 *   3) SU      —— 传统 su 二进制（有 root 的原生 ROM）
 *
 * 重要：本类只暴露自己的 Result / Callback 类型，不把 ShizukuShell.Result
 * 透传给调用方，避免“同名不同型”导致的 incompatible types 编译错误。
 */
public final class PrivShell {

    public enum Chan { SHIZUKU, AIDL, SU, NONE }

    /** 统一结果类型（字段而非方法，调用方用 r.ok / r.out / r.code） */
    public static final class Result {
        public boolean ok;
        public int code = -1;
        public String out = "";
        public String err = "";
        public Chan chan = Chan.NONE;
        public boolean timedOut;

        public static Result fail(String msg) {
            Result r = new Result();
            r.ok = false;
            r.err = msg == null ? "" : msg;
            return r;
        }
    }

    public interface Callback {
        void onLine(String line);
    }

    private static Chan last = Chan.NONE;

    private PrivShell() { }

    /** 当前可用通道；只做轻量探测，不阻塞 */
    public static Chan probe() {
        // Shizuku 为主通道（旧版可用工程验证路径）；su 只在无 binder 时兜底
        if (ShizukuShell.pingBinderCompat()) { last = Chan.SHIZUKU; return Chan.SHIZUKU; }
        if (SuShell.available()) { last = Chan.SU; return Chan.SU; }
        if (ShizukuBinder.probe()) { last = Chan.AIDL; return Chan.AIDL; }
        last = Chan.NONE;
        return Chan.NONE;
    }

    public static Chan lastChan() { return last; }

    public static boolean grantedCompat() {
        return ShizukuShell.pingBinderCompat() && ShizukuShell.checkPermissionCompat();
    }

    public static String backendCompatLabel() {
        Chan c = probe();
        if (c == Chan.SU) {
            int uid = SuShell.uid();
            return "su 直连 (uid=" + uid + ")";
        }
        if (c == Chan.SHIZUKU) return "Shizuku (api)";
        if (c == Chan.AIDL) return "Shizuku (AIDL)";
        return "无特权通道";
    }

    public static Result run(String cmd, long timeoutMs) {
        Chan c = probe();
        Result r;
        if (c == Chan.SU) r = SuShell.run(cmd, timeoutMs);
        else if (c == Chan.SHIZUKU) r = conv(ShizukuShell.runCompat(cmd, timeoutMs));
        else if (c == Chan.AIDL) r = conv(ShizukuBinder.run(cmd, timeoutMs));
        else r = Result.fail("无可用特权通道（su 不可用，Shizuku binder 未连上）");
        if (r != null) r.chan = c;
        return r;
    }

    public static Result runLines(String cmd, Callback cb, long timeoutMs) {
        Chan c = probe();
        Result r;
        if (c == Chan.SU) r = SuShell.runLines(cmd, cb, timeoutMs);
        else if (c == Chan.SHIZUKU) r = conv(ShizukuShell.runLinesCompat(cmd, wrap(cb), timeoutMs));
        else if (c == Chan.AIDL) r = conv(ShizukuBinder.runLines(cmd, wrap(cb), timeoutMs));
        else r = Result.fail("无可用特权通道");
        if (r != null) r.chan = c;
        return r;
    }

    public static Result put(String path, String content) {
        Chan c = probe();
        Result r;
        if (c == Chan.SU) r = SuShell.put(path, content);
        else if (c == Chan.SHIZUKU) r = conv(ShizukuShell.putCompat(path, content));
        else if (c == Chan.AIDL) r = conv(ShizukuBinder.put(path, content));
        else r = Result.fail("无可用特权通道，无法写入 " + path);
        if (r != null) r.chan = c;
        return r;
    }

    /** 请求 Shizuku 授权（MainActivity 右上角按钮） */
    public static void requestPermission() {
        ShizukuShell.requestPermissionCompat();
    }

    /** 把 ShizukuShell.Result 拍平成 PrivShell.Result，杜绝跨类型赋值 */
    private static Result conv(ShizukuShell.Result s) {
        if (s == null) return Result.fail("通道返回空结果");
        Result r = new Result();
        r.ok = s.ok();
        r.code = s.code();
        r.out = s.out();
        r.err = s.err();
        return r;
    }

    /** 把 PrivShell.Callback 包成 ShizukuShell.Callback */
    private static ShizukuShell.Callback wrap(final Callback cb) {
        if (cb == null) return null;
        return new ShizukuShell.Callback() {
            @Override public void onLine(String line) { cb.onLine(line); }
        };
    }

    /** 手动执行提示（无通道时展示给用户抄到终端） */
    public static String manualHint() {
        return "请用 MT管理器终端 / adb shell 执行： sh /sdcard/Download/brq_root_magisk.txt";
    }
}
