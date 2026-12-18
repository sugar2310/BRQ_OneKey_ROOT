package com.brq.tiquan;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 主界面。打开软件分两阶段：
 *  ① 先提示连接 Shizuku 并等待授权（NEED_SHIZUKU 态）
 *  ② 特权通道就绪后，才用 ROOT_CHECK 结果判定三态：
 *  未 root          → 「一键提权」+「复制日志」（黄 / 0%）
 *  已 root 有管理器 → 「打开管理器」+「软重启」（绿 / 100%）
 *  已 root 无管理器 → 「安装管理器」+「软重启」（绿 / 100%）
 */
public class MainActivity extends Activity {

    private static final String PREF = "brq";
    private static final String K_RUNS = "runs";
    private static final int GREEN = 0xFF22E07A;
    private static final int YELLOW = 0xFFF5B301;
    private static final int REQ_INSTALL = 1001;
    private static final long LONG_PRESS_MS = 3000L;

    private GaugeView gauge;
    private TextView tvTitle, tvAuth, tvRuns, tvLog, tvDev, tvKernel, tvSys, tvSelinux;
    private TextView tvRootTitle, tvRootSub, tvClear;
    private View dotAuth, rootIconBox, ivRootIcon;
    private TextView btnRun, btnOpen, btnSoft, btnInstall, btnCopy;
    private ImageButton btnAuth;
    private ScrollView logScroll;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private StringBuilder logBuf = new StringBuilder();
    private int runs;
    private boolean done;
    private String lastLine;
    private int lastLineN;
    private float spin;
    private boolean spinning;
    private boolean authConnected, authGranted;
    private boolean managerInstalled, busy;
    private volatile boolean rootProbeRunning;
    private volatile boolean shizukuProbeRunning;
    private boolean softLongFired;
    private Runnable softLongTick;
    private RootCheck.State rootState = RootCheck.State.NEED_SHIZUKU;
    private ShizukuShell.PermResultListener permListener;
    private Runnable binderRetry;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        bindViews();
        runs = getPrefs().getInt(K_RUNS, 0);
        tvRuns.setText(getString(R.string.runs_fmt, runs));

        fillDeviceInfo();
        enterPending(null);   // 提示文本由阶段 0 探测结果给出，避免重复打印
        installListeners();
        probeShizukuAsync();   // 打开软件第一步：提示连接 Shizuku
        startSpin();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 装完管理器返回时立刻刷新按钮，不必重启 App
        managerInstalled = RootCheck.managerInstalled(getPackageManager());
        if (done) setStage(true);
    }

    @Override
    protected void onDestroy() {
        stopSpin();
        cancelSoftLongPress();
        uninstallListeners();
        ShizukuBinder.release(this);
        super.onDestroy();
    }

    // ---------- 初始化 ----------

    private SharedPreferences getPrefs() {
        return getSharedPreferences(PREF, MODE_PRIVATE);
    }

    private void bindViews() {
        gauge = (GaugeView) findViewById(R.id.gauge);
        tvTitle = (TextView) findViewById(R.id.tv_title);
        tvAuth = (TextView) findViewById(R.id.tv_auth);
        tvRuns = (TextView) findViewById(R.id.tv_runs);
        tvLog = (TextView) findViewById(R.id.tv_log);
        tvDev = (TextView) findViewById(R.id.tv_dev);
        tvKernel = (TextView) findViewById(R.id.tv_kernel);
        tvSys = (TextView) findViewById(R.id.tv_sys);
        tvSelinux = (TextView) findViewById(R.id.tv_selinux);
        tvRootTitle = (TextView) findViewById(R.id.tv_root_title);
        tvRootSub = (TextView) findViewById(R.id.tv_root_sub);
        tvClear = (TextView) findViewById(R.id.tv_clear);
        dotAuth = findViewById(R.id.dot_auth);
        rootIconBox = findViewById(R.id.root_icon_box);
        ivRootIcon = findViewById(R.id.iv_root_icon);
        btnRun = (TextView) findViewById(R.id.btn_run);
        btnOpen = (TextView) findViewById(R.id.btn_open);
        btnSoft = (TextView) findViewById(R.id.btn_soft);
        btnInstall = (TextView) findViewById(R.id.btn_install);
        btnCopy = (TextView) findViewById(R.id.btn_copy);
        btnAuth = (ImageButton) findViewById(R.id.btn_auth);
        logScroll = (ScrollView) findViewById(R.id.log_scroll);

        btnRun.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onRun(); }
        });
        btnOpen.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openManager(); }
        });
        btnSoft.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        startSoftLongPress();
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                        cancelSoftLongPress();
                        if (!softLongFired) onSoftClick();
                        return true;
                    case android.view.MotionEvent.ACTION_CANCEL:
                    case android.view.MotionEvent.ACTION_OUTSIDE:
                        cancelSoftLongPress();
                        return true;
                    default:
                        return true;
                }
            }
        });
        btnAuth.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { requestAuth(); }
        });
        btnInstall.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { installManager(); }
        });
        btnCopy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { copyLog(); }
        });
        tvClear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { clearLog(); }
        });
    }

    private void fillDeviceInfo() {
        tvDev.setText(safe(Build.MODEL));
        tvKernel.setText(safe(System.getProperty("os.version")));
        tvSys.setText(safe(Build.VERSION.RELEASE) + " (SDK " + Build.VERSION.SDK_INT + ")");
        setSelinuxUi(readSELinuxState());
    }

    private static String safe(String s) {
        return TextUtils.isEmpty(s) ? "—" : s;
    }

    /**
     * 设备信息栏要的是 SELinux 全局状态（Enforcing / Permissive），
     * 不是 /proc/self/attr/current 那串进程上下文（旧实现显示成 u:r:untrusted_app）。
     * 优先读 /sys/fs/selinux/enforce：1=Enforcing，0=Permissive，普通 App 可读。
     */
    private static String readSELinuxState() {
        try {
            java.io.RandomAccessFile r =
                    new java.io.RandomAccessFile("/sys/fs/selinux/enforce", "r");
            try {
                String l = r.readLine();
                if (l != null) {
                    l = l.trim();
                    if ("1".equals(l)) return "Enforcing";
                    if ("0".equals(l)) return "Permissive";
                }
            } finally { r.close(); }
        } catch (Throwable ignored) { }
        // 兜底：少数 ROM 把状态编进 /proc/self/attr/current 的域字段
        try {
            java.io.RandomAccessFile r =
                    new java.io.RandomAccessFile("/proc/self/attr/current", "r");
            try {
                String l = r.readLine();
                if (l != null && l.toLowerCase().contains("permissive")) return "Permissive";
                if (l != null && l.toLowerCase().contains("enforcing")) return "Enforcing";
            } finally { r.close(); }
        } catch (Throwable ignored) { }
        return "Unknown";
    }

    /** 特权通道 ROOT_CHECK 回来后，用真实输出复核并刷新这一行 */
    private static String parseSelinuxState(String out) {
        if (TextUtils.isEmpty(out)) return null;
        for (String raw : out.split("\n")) {
            String l = raw.trim();
            if (l.startsWith("BRQ_SELINUX=")) {
                String v = l.substring("BRQ_SELINUX=".length()).trim();
                if (v.equalsIgnoreCase("Enforcing") || v.equals("1")) return "Enforcing";
                if (v.equalsIgnoreCase("Permissive") || v.equals("0")) return "Permissive";
            }
        }
        return null;
    }

    private void setSelinuxUi(String state) {
        tvSelinux.setText(getString(R.string.selinux_fmt, state));
        if ("Permissive".equals(state)) tvSelinux.setTextColor(getColor(R.color.ok));
        else if ("Enforcing".equals(state)) tvSelinux.setTextColor(getColor(R.color.wait));
        else tvSelinux.setTextColor(getColor(R.color.txt_dim));
    }

    // ---------- 授权状态（由真实探测结果驱动，不再写死） ----------

    /** connected = binder 是否连上；granted = checkSelfPermission 是否为 GRANTED */
    private void updateAuthUi(boolean connected, boolean granted) {
        authConnected = connected;
        authGranted = granted;
        if (done) {
            tvAuth.setText(rootState == RootCheck.State.ROOT_NO_MANAGER
                    ? R.string.auth_root_no_manager : R.string.auth_done);
            tvAuth.setTextColor(getColor(R.color.ok));
            dotAuth.setBackgroundResource(R.drawable.dot_green);
            btnAuth.setVisibility(View.GONE);
        } else if (!connected) {
            tvAuth.setText(R.string.auth_need_shizuku);
            tvAuth.setTextColor(getColor(R.color.txt_dim));
            dotAuth.setBackgroundResource(R.drawable.dot_red);
            btnAuth.setVisibility(View.VISIBLE);
        } else if (!granted) {
            tvAuth.setText(R.string.auth_conn_no);
            tvAuth.setTextColor(getColor(R.color.wait));
            dotAuth.setBackgroundResource(R.drawable.dot_cur);
            btnAuth.setVisibility(View.VISIBLE);
        } else {
            tvAuth.setText(R.string.auth_wait);
            tvAuth.setTextColor(getColor(R.color.ok));
            dotAuth.setBackgroundResource(R.drawable.dot_green);
            btnAuth.setVisibility(View.GONE);
        }
    }

    /** 轻量异步刷新授权状态，供 binder 回调使用 */
    private void refreshAuthAsync() {
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean c = ShizukuShell.pingBinderCompat();
                final boolean g = c && ShizukuShell.checkPermissionCompat();
                ui.post(new Runnable() {
                    @Override public void run() { updateAuthUi(c, g); }
                });
            }
        }).start();
    }

    // ---------- 两态切换 ----------

    private void setStage(boolean success) {
        done = success;
        rootState = RootCheck.state(success, managerInstalled);
        if (success) {
            gauge.setAccent(GREEN);
            gauge.setProgress(100);
            gauge.setLabels("DONE", "完成");
            tvTitle.setText(rootState == RootCheck.State.ROOT_NO_MANAGER
                    ? R.string.title_no_manager : R.string.title_done);
            updateAuthUi(authConnected, authGranted);
            rootIconBox.setBackgroundResource(R.drawable.bg_icon_ok);
            ((android.widget.ImageView) ivRootIcon).setImageResource(R.drawable.ic_magisk);
            tvRootTitle.setText(R.string.root_ok_title);
            tvRootSub.setText(rootState == RootCheck.State.ROOT_NO_MANAGER
                    ? R.string.root_sub_no_mgr : R.string.root_sub_ok);
        } else {
            gauge.setAccent(YELLOW);
            gauge.setProgress(0);
            gauge.setLabels("READY", "待命");
            tvTitle.setText(R.string.title_wait);
            updateAuthUi(authConnected, authGranted);
            rootIconBox.setBackgroundResource(R.drawable.bg_icon_wait);
            ((android.widget.ImageView) ivRootIcon).setImageResource(R.drawable.ic_lock);
            tvRootTitle.setText(R.string.root_none);
            tvRootSub.setText(R.string.root_sub_wait);
        }
        applyButtons();
    }

    /** 三态按钮显隐：同一时刻只显示「主操作 + 次操作」各一个，高度不变 */
    private void applyButtons() {
        btnRun.setVisibility(View.GONE);
        btnOpen.setVisibility(View.GONE);
        btnInstall.setVisibility(View.GONE);
        btnCopy.setVisibility(View.GONE);
        btnSoft.setVisibility(View.GONE);
        if (busy) {
            btnRun.setVisibility(View.VISIBLE);
            btnRun.setEnabled(false);
            btnRun.setText(R.string.btn_run_ing);
            return;
        }
        btnRun.setEnabled(true);
        btnRun.setText(R.string.btn_run);
        if (rootState == RootCheck.State.NEED_SHIZUKU) {
            btnRun.setVisibility(View.VISIBLE);
            btnRun.setText(R.string.btn_recheck);
            btnCopy.setVisibility(View.VISIBLE);
        } else if (rootState == RootCheck.State.NO_ROOT) {
            btnRun.setVisibility(View.VISIBLE);
            btnCopy.setVisibility(View.VISIBLE);
        } else if (rootState == RootCheck.State.ROOT_MANAGER) {
            btnOpen.setVisibility(View.VISIBLE);
            btnSoft.setVisibility(View.VISIBLE);
        } else {
            // 未装管理器：软重启按钮显示但置灰，点击提示待安装管理器
            btnInstall.setVisibility(View.VISIBLE);
            btnSoft.setVisibility(View.VISIBLE);
            btnSoft.setAlpha(0.38f);
            btnSoft.setTextColor(getColor(R.color.txt_dim));
            return;
        }
        // 有管理器：软重启恢复正常视觉（短点提示长按，长按 3 秒才生效）
        btnSoft.setAlpha(1.0f);
        btnSoft.setTextColor(getColor(R.color.txt_main));
    }

    private void setRunning() {
        gauge.setAccent(YELLOW);
        gauge.setProgress(0);
        gauge.setLabels("RUNNING", "提权中");
        tvTitle.setText(R.string.title_run);
        spinning = true;
        busy = true;
        applyButtons();
    }

    // ---------- 日志 ----------

    private void line(String s) {
        if (TextUtils.isEmpty(s)) return;
        if (s.equals(lastLine)) {
            lastLineN++;
            replaceLastLine(s + "  (×" + lastLineN + ")");
            return;
        }
        lastLine = s;
        lastLineN = 1;
        appendLine(s);
    }

    private void appendLine(String s) {
        logBuf.append(s).append('\n');
        if (logBuf.length() > 20000) {
            logBuf.delete(0, logBuf.length() - 20000);
        }
        tvLog.setText(logBuf.toString());
        scrollLog();
    }

    private void replaceLastLine(String s) {
        int i = logBuf.lastIndexOf("\n");
        if (i >= 0) logBuf.delete(i + 1, logBuf.length());
        else logBuf.setLength(0);
        logBuf.append(s).append('\n');
        tvLog.setText(logBuf.toString());
        scrollLog();
    }

    private void scrollLog() {
        ui.post(new Runnable() {
            @Override public void run() { logScroll.fullScroll(View.FOCUS_DOWN); }
        });
    }

    private void clearLog() {
        logBuf.setLength(0);
        lastLine = null;
        lastLineN = 0;
        tvLog.setText("");
    }

    // ---------- 探测 ----------

    /** 第 0 态：还没拿到特权通道时，界面停在「待连接」，绝不显示 root 结论 */
    private void enterPending(String reason) {
        // reason 仅作可选日志；常规提示由探测处统一打印，避免重复行
        done = false;
        rootState = RootCheck.State.NEED_SHIZUKU;
        gauge.setAccent(YELLOW);
        gauge.setProgress(0);
        gauge.setLabels("WAIT", "待连接");
        tvTitle.setText(R.string.title_need_shizuku);
        rootIconBox.setBackgroundResource(R.drawable.bg_icon_wait);
        ((android.widget.ImageView) ivRootIcon).setImageResource(R.drawable.ic_lock);
        tvRootTitle.setText(R.string.root_none);
        tvRootSub.setText(R.string.root_sub_need_shizuku);
        updateAuthUi(authConnected, authGranted);
        applyButtons();
        if (!TextUtils.isEmpty(reason)) line("[i] " + reason);
    }

    /**
     * 打开软件第一步：只检查 Shizuku binder 与授权状态，并明确提示用户去连接 / 授权。
     * 特权通道没就绪前不跑 ROOT_CHECK，也不对 root 状态做任何判定。
     */
    private void probeShizukuAsync() {
        if (shizukuProbeRunning) return;
        shizukuProbeRunning = true;
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean shizu = ShizukuShell.pingBinderCompat();
                final boolean granted = shizu && PrivShell.grantedCompat();
                final String label = PrivShell.backendCompatLabel();
                final int localSig = RootCheck.localRootSignal(MainActivity.this);
                ui.post(new Runnable() {
                    @Override public void run() {
                        shizukuProbeRunning = false;
                        line("[probe] 正在检查 Shizuku 连接…");
                        line("[特权后端] " + label);
                        if (shizu) {
                            line("[probe] Shizuku binder 已连接");
                            line("[授权] checkSelfPermission = " + (granted ? "GRANTED" : "DENIED"));
                        } else {
                            line("[probe] Shizuku binder 未连上");
                        }
                        // 本地信号只作为辅助线索打印，不参与判定
                        line("[i] 本地信号：" + RootCheck.signalLabel(localSig));
                        updateAuthUi(shizu, granted);
                        if (!shizu) {
                            line("[i] " + getString(R.string.tip_connect_first));
                            enterPending(null);
                        } else if (!granted) {
                            line("[i] " + getString(R.string.tip_grant_first));
                            enterPending(null);
                        } else {
                            line("[i] " + getString(R.string.tip_channel_ready));
                            probeRootAsync();      // 特权通道就绪，才检测状态
                        }
                    }
                });
            }
        }).start();
    }

    /**
     * 第二步：判定一律以特权通道 ROOT_CHECK 的结果为准。
     * 命令没跑成时显示「检测失败」并停在待连接态，绝不据此判未 root。
     */
    private void probeRootAsync() {
        if (rootProbeRunning) return;
        rootProbeRunning = true;
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean shizu = ShizukuShell.pingBinderCompat();
                final boolean granted = shizu && PrivShell.grantedCompat();
                final PrivShell.Result r = PrivShell.run(Actions.ROOT_CHECK, 20000L);
                final boolean mgr = RootCheck.managerInstalled(getPackageManager());
                final boolean channelOk = r != null && r.ok;
                final boolean rooted = channelOk && RootCheck.hasRoot(r.out);
                final String detail = r == null ? "" : r.out;
                final String err = r == null ? "通道无返回" : r.err;
                ui.post(new Runnable() {
                    @Override public void run() {
                        rootProbeRunning = false;
                        line("[probe] 正在检查 ROOT 状态…");
                        if (!channelOk) {
                            line("[warn] 特权通道检测失败：" + (TextUtils.isEmpty(err) ? "退出码非 0" : err));
                            line("[i] " + getString(R.string.tip_channel_fail));
                            updateAuthUi(shizu, granted);
                            enterPending(null);
                            tvAuth.setText(R.string.auth_channel_fail);
                            return;
                        }
                        if (!TextUtils.isEmpty(detail)) {
                            String[] ls = detail.split("\n");
                            for (String t : ls) {
                                if (!TextUtils.isEmpty(t) && !t.startsWith("BRQ_NO_MAGISK"))
                                    line("[root.check] " + t);
                            }
                        }
                        // 设备已 root ≠ 本 App 的执行通道是 root：Shizuku(adb) 给的是 uid 2000 shell
                        String uidLine = TextUtils.isEmpty(detail) ? "?" : detail.split("\n")[0].trim();
                        line("[chan] 执行身份 uid=" + uidLine
                                + ("0".equals(uidLine) ? "（root）" : "（shell，root 命令需 su 提权）"));
                        String se = parseSelinuxState(detail);
                        if (se != null) {
                            setSelinuxUi(se);
                            line("[selinux] " + se + "（依据：特权通道）");
                        }
                        line("[root] " + (rooted ? "已 root" : "未 root") + "（依据：特权探测）");
                        line("[mgr] 管理器 " + (mgr ? "已安装" : "未安装"));
                        line("[stage] " + RootCheck.stateLabel(RootCheck.state(rooted, mgr)));
                        if (rooted && !mgr) line("[i] " + getString(R.string.tip_soft_wait));
                        else if (rooted) line("[i] " + getString(R.string.tip_long_press_3s));
                        updateAuthUi(shizu, granted);
                        managerInstalled = mgr;
                        setStage(rooted);
                    }
                });
            }
        }).start();
    }

    // ---------- 动作 ----------

    private void requestAuth() {
        if (!ShizukuShell.pingBinderCompat()) {
            line("[i] " + getString(R.string.tip_start_service));
            Toast.makeText(this, R.string.tip_start_service, Toast.LENGTH_SHORT).show();
            probeShizukuAsync();
            return;
        }
        line("[i] 已向 Shizuku 请求授权，请在弹窗中允许");
        PrivShell.requestPermission();
        // 监听器已在 installListeners() 注册，ShizukuShell 内部也做了去重，勿重复添加
    }

    private void onRun() {
        if (rootState == RootCheck.State.NEED_SHIZUKU) {
            line("[i] 重新检查 Shizuku 连接与授权状态");
            probeShizukuAsync();
            return;
        }
        setRunning();
        line("[fyl] 开始执行提权流程…");

        final String cmd = Actions.runScript();
        new Thread(new Runnable() {
            @Override public void run() {
                PrivShell.Result r = PrivShell.runLines(cmd, new PrivShell.Callback() {
                    @Override public void onLine(final String l) {
                        ui.post(new Runnable() { @Override public void run() { line(l); } });
                    }
                }, 300000L);
                finishRun(r);
            }
        }).start();
    }

    private void finishRun(final PrivShell.Result r) {
        ui.post(new Runnable() {
            @Override public void run() {
                spinning = false;
                busy = false;
                if (r != null && r.ok) {
                    runs++;
                    getPrefs().edit().putInt(K_RUNS, runs).apply();
                    tvRuns.setText(getString(R.string.runs_fmt, runs));
                    line("[done] 提权流程结束，正在复核 ROOT 状态");
                    probeShizukuAsync();  // 以特权通道真实结果决定下一组按钮
                    return;
                } else {
                    String e = (r == null) ? "未知错误" : r.err;
                    line("[fail] 提权失败：" + (TextUtils.isEmpty(e) ? "退出码 " + (r == null ? -1 : r.code) : e));
                    line("[i] " + PrivShell.manualHint());
                    applyButtons();
                }
            }
        });
    }

    /** 未 root 态的次按钮：把 CONSOLE 内容复制到剪贴板，方便贴到终端排查 */
    private void copyLog() {
        String txt = logBuf.toString();
        if (TextUtils.isEmpty(txt)) {
            Toast.makeText(this, "日志为空", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("BRQ-CONSOLE", txt));
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
        }
    }

    /** 已 root 但无管理器：直接调起内置 magisk_manager.apk 的系统安装界面 */
    private void installManager() {
        try {
            final java.io.File f = ApkProvider.ensureApk(this);
            line("[i] 已准备内置安装包 magisk_manager.apk (" + (f.length() / 1024 / 1024) + " MB)");
            Intent it = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            // 必须用 setDataAndType：单独 setData()/setType() 会互相清空对方
            it.setDataAndType(ApkProvider.apkUri(this),
                    "application/vnd.android.package-archive");
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            // 不加 FLAG_ACTIVITY_NEW_TASK：带它时 onActivityResult 不会回调
            it.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true);
            it.putExtra(Intent.EXTRA_RETURN_RESULT, true);
            try {
                startActivityForResult(it, REQ_INSTALL);
                line("[i] 已调起系统安装器，请在弹窗中确认安装");
            } catch (android.content.ActivityNotFoundException e) {
                // 部分 ROM 只认 ACTION_VIEW，再不行才走特权通道
                try {
                    Intent v = new Intent(Intent.ACTION_VIEW);
                    v.setDataAndType(ApkProvider.apkUri(this),
                            "application/vnd.android.package-archive");
                    v.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(v);
                    line("[i] 已调起安装界面（VIEW），请在弹窗中确认安装");
                } catch (android.content.ActivityNotFoundException e2) {
                    line("[warn] 系统安装器不可用，改用特权通道安装");
                    installByShell(f.getAbsolutePath());
                }
            }
        } catch (Throwable t) {
            line("[fail] 内置安装包读取失败：" + t.getMessage());
        }
    }

    /** 兜底：用特权通道 pm install 安装已落地的 APK */
    private void installByShell(final String path) {
        new Thread(new Runnable() {
            @Override public void run() {
                final PrivShell.Result r = PrivShell.run(Actions.installManager(path), 120000L);
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (r != null && !TextUtils.isEmpty(r.out)) {
                            String[] ls = r.out.split("\n");
                            for (String t : ls) if (!TextUtils.isEmpty(t)) line("[install] " + t);
                        }
                        if (r != null && r.ok) {
                            line("[done] 管理器安装完成");
                            probeRootAsync();
                        } else {
                            String e = r == null ? "通道无返回" : r.err;
                            line("[fail] 安装失败：" + (TextUtils.isEmpty(e) ? "退出码非 0" : e));
                        }
                    }
                });
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_INSTALL) {
            line(resultCode == RESULT_OK ? "[done] 系统安装器返回成功" : "[i] 已返回安装界面，复核安装状态");
            // 无论结果如何都复核：部分 ROM 不回传 RESULT_OK，但包已装上
            managerInstalled = RootCheck.managerInstalled(getPackageManager());
            if (done) setStage(true);
        }
    }

    private void openManager() {
        for (String p : RootCheck.managerPackages()) {
            Intent i = getPackageManager().getLaunchIntentForPackage(p);
            if (i != null) {
                startActivity(i);
                return;
            }
        }
        Toast.makeText(this, "未找到 Magisk / KernelSU 管理器", Toast.LENGTH_SHORT).show();
    }

    /** 短点击：按当前状态给提示，绝不直接软重启 */
    private void onSoftClick() {
        if (rootState == RootCheck.State.ROOT_NO_MANAGER) {
            line("[i] " + getString(R.string.tip_need_manager));
            Toast.makeText(this, R.string.tip_need_manager, Toast.LENGTH_SHORT).show();
        } else if (rootState == RootCheck.State.ROOT_MANAGER) {
            line("[i] " + getString(R.string.tip_long_press_3s));
            Toast.makeText(this, R.string.tip_long_press_3s, Toast.LENGTH_SHORT).show();
        }
    }

    /** 按下开始计时；置灰态不启动计时 */
    private void startSoftLongPress() {
        softLongFired = false;
        if (rootState != RootCheck.State.ROOT_MANAGER) return;
        cancelSoftLongPress();
        line("[i] " + getString(R.string.tip_long_start));
        softLongTick = new Runnable() {
            @Override public void run() {
                softLongFired = true;
                softLongTick = null;
                Toast.makeText(MainActivity.this, R.string.tip_long_done, Toast.LENGTH_SHORT).show();
                line("[done] 长按 3 秒完成，执行软重启");
                doSoftReboot();
            }
        };
        ui.postDelayed(softLongTick, LONG_PRESS_MS);
    }

    private void cancelSoftLongPress() {
        if (softLongTick != null) {
            ui.removeCallbacks(softLongTick);
            softLongTick = null;
        }
    }

    /** 软重启指令是否真的下发：退出码可能因 zygote 重启杀进程读不到，故以输出标记为准 */
    private static boolean softSent(PrivShell.Result r) {
        return r != null && (r.ok || (r.out != null && r.out.contains("BRQ_SOFT_OK")));
    }

    /** 把命令输出/错误逐行打进 CONSOLE（子线程 → 主线程） */
    private void logResult(final PrivShell.Result r, final String tag) {
        if (r == null) return;
        final String text = (TextUtils.isEmpty(r.out) ? "" : r.out)
                + "\n" + (TextUtils.isEmpty(r.err) ? "" : r.err);
        ui.post(new Runnable() {
            @Override public void run() {
                String[] ls = text.split("\n");
                for (String t : ls) if (!TextUtils.isEmpty(t)) line(tag + t);
            }
        });
    }

    private void doSoftReboot() {
        line("[fyl] 下发软重启指令…");
        line("[warn] zygote 重启会黑屏 1~3 分钟，框架类模块有卡开机风险");
        new Thread(new Runnable() {
            @Override public void run() {
                PrivShell.Result pre = PrivShell.run(Actions.PREP, 20000L);
                logResult(pre, "[prep] ");
                // 留时间给 Magisk 超级用户弹窗
                PrivShell.Result r = PrivShell.run(Actions.SOFTREBOOT, 45000L);
                logResult(r, "[soft] ");
                boolean ok = softSent(r);
                if (!ok) {
                    ui.post(new Runnable() {
                        @Override public void run() { line("[i] zygote 重启未下发，尝试 system_server…"); }
                    });
                    PrivShell.Result r2 = PrivShell.run(Actions.SOFTREBOOT_FALLBACK, 30000L);
                    logResult(r2, "[soft] ");
                    ok = softSent(r2);
                }
                final boolean sent = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (sent) {
                            Toast.makeText(MainActivity.this, R.string.msg_ok, Toast.LENGTH_SHORT).show();
                            line("[done] 软重启指令已下发（黑屏 1~3 分钟属正常）");
                        } else {
                            line("[fail] 软重启未下发：Shizuku(adb) 是 shell 身份，且未找到可用的 Magisk su");
                            line("[i] 去 Magisk 管理器 → 超级用户 允许 shell，再长按软重启");
                            line("[i] 或直接在 Magisk 管理器里点重启 / 用 root 方式启动 Shizuku(Sui)");
                        }
                    }
                });
                if (sent) {
                    try { Thread.sleep(1200); } catch (InterruptedException ignored) { }
                    finishAffinityCompat();
                }
            }
        }).start();
    }

    private void finishAffinityCompat() {
        ui.post(new Runnable() {
            @Override public void run() {
                try { finishAffinity(); } catch (Throwable t) { finish(); }
            }
        });
    }

    // ---------- Shizuku 监听器 ----------

    private ShizukuShell.PermResultListener getPermListener() {
        if (permListener == null) {
            permListener = new ShizukuShell.PermResultListener() {
                @Override
                public void onPermissionResult(final int requestCode, final int grantResult) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (grantResult == 0) {
                                line("[done] Shizuku 授权成功");
                                updateAuthUi(true, true); // 授权≠提权，仍是待命态
                                probeShizukuAsync();      // 授权后走完整两阶段检测
                            } else {
                                line("[fail] Shizuku 授权被拒绝");
                                updateAuthUi(authConnected, false);
                            }
                        }
                    });
                }
            };
        }
        return permListener;
    }

    private void installListeners() {
        ShizukuShell.addBinderListenerCompat(binderCb);
        ShizukuShell.addPermListener(getPermListener());
        // 防止注册时 binder 已连上而漏掉首帧
        binderRetry = new Runnable() {
            @Override public void run() {
                if (ShizukuShell.pingBinderCompat()) {
                    line("[probe] Shizuku binder 已连接（监听回调）");
                    probeShizukuAsync();   // 首帧 binder 晚到，重新走连接检测
                }
            }
        };
        ui.postDelayed(binderRetry, 600);
    }

    private void uninstallListeners() {
        if (binderRetry != null) ui.removeCallbacks(binderRetry);
        ShizukuShell.removeBinderListenerCompat(binderCb);
        if (permListener != null) ShizukuShell.removePermListener(permListener);
    }

    private final Runnable binderCb = new Runnable() {
        @Override public void run() {
            ui.post(new Runnable() {
                @Override public void run() {
                    line("[probe] Shizuku binder 状态变化");
                    probeShizukuAsync();   // binder 状态变化，重新走连接检测
                }
            });
        }
    };

    // ---------- 待命态刻度微光 ----------

    private void startSpin() {
        ui.post(spinTick);
    }

    private void stopSpin() {
        spinning = false;
        ui.removeCallbacks(spinTick);
    }

    private final Runnable spinTick = new Runnable() {
        @Override public void run() {
            if (spinning || !done) {
                spin += 6f;
                gauge.setSpin(spin);
                ui.postDelayed(this, 120);
            }
        }
    };
}
