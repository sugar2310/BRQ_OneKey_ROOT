package com.brq.tiquan;

/**
 * 所有特权命令集中在这里。
 * 引号规则（踩过坑）：Java 字符串里的双引号必须转义；shell 嵌套引号不超过两层。
 */
public final class Actions {

    private Actions() { }

    /** su 客户端候选：Magisk live 不保证 su 在 PATH，必须逐个找 */
    private static final String SU_LIST =
            "/system/bin/su /system/xbin/su /data/adb/magisk/su /sbin/su su";

    /** 软重启前置：打印身份、Magisk 版本、可用 su 入口、zygote 状态 */
    public static final String PREP =
            "id; magisk -v 2>/dev/null || echo magisk=n/a; "
            + "getprop sys.boot_completed; "
            + "for s in " + SU_LIST + "; do "
            + "command -v \"$s\" >/dev/null 2>&1 && echo \"[su] $s 可用\"; done; "
            + "p=$(magisk --path 2>/dev/null); "
            + "[ -n \"$p\" ] && echo \"[magisk] path=$p\"; "
            + "ps -A -o PID,NAME 2>/dev/null | grep -E 'zygote|system_server' | head -5";

    /**
     * 软重启指令：先 root 直发；否则经 Magisk su 提权下发。
     * Shizuku(adb) 的 newProcess 是 uid 2000 shell，直接 setprop 必被拒，
     * 所以必须走 su。成功打 BRQ_SOFT_OK 标记（zygote 重启会杀 App，
     * 退出码可能读不到，标记比 waitFor 可靠）。
     */
    private static String softRebootCmd(String target) {
        return "sh -c '"
                + "if [ \"$(id -u)\" = 0 ]; then setprop ctl.restart " + target
                + "; echo BRQ_SOFT_OK; exit 0; fi; "
                + "for s in " + SU_LIST + "; do "
                + "command -v \"$s\" >/dev/null 2>&1 || continue; "
                + "echo \"[su] try $s\"; "
                + "if \"$s\" -c \"setprop ctl.restart " + target + "\" 2>/dev/null; then "
                + "echo BRQ_SOFT_OK_SU; exit 0; fi; "
                + "done; "
                + "p=$(magisk --path 2>/dev/null); "
                + "if [ -n \"$p\" ] && [ -x \"$p/su\" ]; then "
                + "echo \"[su] try $p/su\"; "
                + "\"$p/su\" -c \"setprop ctl.restart " + target
                + "\" && { echo BRQ_SOFT_OK_SU; exit 0; }; fi; "
                + "echo \"[FAIL] uid=$(id -u) 无可用 root 提权入口\"; exit 3'";
    }

    /** 软重启主指令：zygote 重启（真·软重启，不碰 bootloader） */
    public static final String SOFTREBOOT = softRebootCmd("zygote");

    /** 回落：只重启 system_server（Magisk 部分重载） */
    public static final String SOFTREBOOT_FALLBACK = softRebootCmd("system_server");

    /** 启动优先检查：ROOT / Magisk live 特征探测（无副作用、只读） */
    public static final String ROOT_CHECK =
            "id -u; "
            + "magisk -v 2>/dev/null || echo BRQ_NO_MAGISK; "
            + "ls -d /data/adb/magisk 2>/dev/null || echo BRQ_NO_MAGISK_DIR; "
            + "ps -A -o NAME 2>/dev/null | grep -E 'magiskd|zygote' | head -8; "
            + "echo \"BRQ_SELINUX=$(getenforce 2>/dev/null || cat /sys/fs/selinux/enforce 2>/dev/null)\"; "
            + "echo BRQ_CHECK_DONE";

    /** 兜底：系统安装器不可用时，用特权通道静默安装已落地的 APK */
    public static String installManager(String apkPath) {
        return "pm install -r \"" + apkPath + "\"";
    }

    /** 一键提权：执行已推送的脚本 */
    public static String runScript() {
        return "sh /sdcard/Download/brq_root_magisk.txt";
    }

    /** 已 live 则跳过 up，已 root 跳过 go（脚本自带守卫） */
    public static String runScriptLive() {
        return "sh /sdcard/Download/brq_root_magisk.txt --live";
    }

    /** 解析模式：只探测不注入 */
    public static String probe() {
        return "id; uname -a; getprop ro.product.model; "
                + "ls -l /data/adb/magisk 2>/dev/null | head -5; "
                + "ps -A -o PID,NAME 2>/dev/null | grep -E 'magisk|zygote' | head -8";
    }
}
