package com.brq.tiquan;

import android.content.Context;
import android.content.pm.PackageManager;
import java.io.File;

/**
 * 打开 App 时优先做的 ROOT 状态判定。
 *
 * 用户机器是鸿蒙 + Magisk live（内存态）：不落 su 二进制、Shizuku 给的是
 * uid 2000 的 shell。所以「已 root」不能只看 id -u，必须同时认
 * magisk -v / /data/adb/magisk / magiskd 进程这些 live 特征。
 */
public final class RootCheck {

    /**
     * 界面态。NEED_SHIZUKU 是打开软件时的第 0 态：
     * Shizuku 未连接 / 未授权 / 特权通道检测失败，都停在这里，
     * 不显示「未 root」，也不显示 root 相关按钮。
     * 只有特权通道真正跑通后，才进入后面三态。
     */
    public enum State { NEED_SHIZUKU, NO_ROOT, ROOT_MANAGER, ROOT_NO_MANAGER }

    /** 常见管理器包名；已在 Manifest 的 <queries> 中声明，Android 11+ 可见 */
    private static final String[] MANAGERS = {
            "com.topjohnwu.magisk",
            "io.github.vvb2060.magisk",
            "me.weishu.kernelsu"
    };

    private RootCheck() { }

    public static String[] managerPackages() { return MANAGERS.clone(); }

    /** 解析 Actions.ROOT_CHECK 的输出，判断当前是否已取得 root / Magisk live */
    public static boolean hasRoot(String out) {
        if (out == null) return false;
        String[] ls = out.split("\n");
        boolean uid0 = false, magiskVer = false, magiskDir = false, magiskd = false;
        for (String raw : ls) {
            if (raw == null) continue;
            String l = raw.trim();
            if (l.equals("0")) uid0 = true;
            else if (l.equals("/data/adb/magisk")) magiskDir = true;
            else if (l.contains("magiskd")) magiskd = true;
            else if (!l.startsWith("BRQ_NO_MAGISK")
                    && (l.contains("MAGISK") || l.contains("Magisk") || l.contains("magisk-v")))
                magiskVer = true;
        }
        return uid0 || magiskVer || magiskDir || magiskd;
    }

    /** 用 PackageManager 判断管理器是否已安装（依赖 Manifest queries 声明） */
    public static boolean managerInstalled(PackageManager pm) {
        if (pm == null) return false;
        for (String p : MANAGERS) {
            try {
                if (pm.getLaunchIntentForPackage(p) != null) return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    /** 本地信号位：仅用于 CONSOLE 辅助说明，不参与 root 判定 */
    public static final int SIG_MANAGER = 1;
    public static final int SIG_MAGISK_TRACE = 2;

    /**
     * 不依赖任何特权通道的本地信号。
     * 注意：判定一律以特权通道 ROOT_CHECK 的结果为准，这里只给日志提供
     * 辅助线索，绝不用来推断「已 root」或「未 root」。
     */
    public static int localRootSignal(Context c) {
        int sig = 0;
        if (managerInstalled(c.getPackageManager())) sig |= SIG_MANAGER;
        // 以下路径对 untrusted_app 多数不可读，能读到就是强证据；读不到不影响判定
        String[] paths = {
                "/data/adb/magisk", "/data/adb/magisk.db", "/sbin/.magisk",
                "/debug_ramdisk/.magisk", "/sbin/magisk", "/system/bin/magisk"
        };
        for (String p : paths) {
            try { if (new File(p).exists()) { sig |= SIG_MAGISK_TRACE; break; } }
            catch (Throwable ignored) { }
        }
        return sig;
    }

    public static String signalLabel(int sig) {
        if ((sig & SIG_MAGISK_TRACE) != 0) return "Magisk 系统痕迹可见";
        if ((sig & SIG_MANAGER) != 0) return "管理器已安装";
        return "无本地信号";
    }

    public static State state(boolean rooted, boolean managerInstalled) {
        if (!rooted) return State.NO_ROOT;
        return managerInstalled ? State.ROOT_MANAGER : State.ROOT_NO_MANAGER;
    }

    public static String stateLabel(State s) {
        if (s == State.NEED_SHIZUKU) return "等待 Shizuku / 特权通道";
        if (s == State.ROOT_MANAGER) return "已 root · 管理器已安装";
        if (s == State.ROOT_NO_MANAGER) return "已 root · 管理器未安装";
        return "未 root";
    }
}
