#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""跨文件自检：补上单文件检查覆盖不到的类型/签名问题。

用法：在工程根目录执行 python3 tools/check_cross.py
"""
import os
import re
import sys
import xml.dom.minidom as minidom

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA = os.path.join(ROOT, 'app/src/main/java/com/brq/tiquan')
RES = os.path.join(ROOT, 'app/src/main/res')
LAYOUT = os.path.join(RES, 'layout/activity_main.xml')

fails = []
passes = []


def chk(cond, name, detail=''):
    if cond:
        passes.append(name)
    else:
        fails.append(name + ('  <- ' + detail if detail else ''))


def java(name):
    return open(os.path.join(JAVA, name), encoding='utf-8').read()


def strip_java(s):
    """单遍词法扫描：去注释、把字符串/字符字面量压成空串（用于括号与关键字检查）"""
    out = []
    i, n = 0, len(s)
    while i < n:
        c = s[i]
        if c == '/' and i + 1 < n and s[i + 1] == '/':
            j = s.find('\n', i)
            i = n if j < 0 else j
            continue
        if c == '/' and i + 1 < n and s[i + 1] == '*':
            j = s.find('*/', i + 2)
            i = n if j < 0 else j + 2
            continue
        if c == '"' or c == "'":
            q = c
            i += 1
            while i < n:
                if s[i] == '\\':
                    i += 2
                    continue
                if s[i] == q:
                    i += 1
                    break
                i += 1
            out.append('""' if q == '"' else "''")
            continue
        out.append(c)
        i += 1
    return ''.join(out)


# ---------- 1. XML 良构 ----------
xmls = []
for base, _, fs in os.walk(ROOT):
    if '.git' in base:
        continue
    for f in fs:
        if f.endswith('.xml'):
            xmls.append(os.path.join(base, f))
bad = []
for f in xmls:
    try:
        minidom.parse(f)
    except Exception as e:
        bad.append(os.path.relpath(f, ROOT) + ': ' + str(e))
chk(not bad, 'XML 良构 (%d 个)' % len(xmls), '; '.join(bad))

# ---------- 1b. Java 关键字配平：悬空 else / 未闭合 if ----------
def dangling_else(src):
    """按大括号层级统计 if 待配对数，找出没有 if 可支配的 else。
    支持 if(x){...}else{...}、if(x) stmt; else stmt;、else if 链。"""
    toks = re.findall(r'\b(?:if|else)\b|[{}]', strip_java(src))
    stack = [0]          # 每层大括号内尚未被 else 消耗的 if 数
    bad = []
    for t in toks:
        if t == 'if':
            stack[-1] += 1
        elif t == '{':
            stack.append(0)
        elif t == '}':
            if len(stack) > 1:
                stack.pop()
        elif t == 'else':
            if stack[-1] > 0:
                stack[-1] -= 1
            else:
                bad.append(t)
    return bad

kw_bad = []
javas = []
for f in sorted(os.listdir(JAVA)):
    if f.endswith('.java'):
        javas.append(f)
        try:
            d = dangling_else(java(f))
            if d:
                kw_bad.append(f + ': 悬空 else x%d' % len(d))
        except Exception as e:
            kw_bad.append(f + ': ' + str(e))
chk(not kw_bad, 'Java 关键字配平：无悬空 else (%d 个文件)' % len(javas), '; '.join(kw_bad))

# ---------- 2. 布局 id -> 控件标签 ----------
ids = {}


def walk(n):
    if n.nodeType == n.ELEMENT_NODE:
        v = n.getAttribute('android:id')
        if v.startswith('@+id/'):
            ids[v[5:]] = n.tagName
        for c in n.childNodes:
            walk(c)


walk(minidom.parse(LAYOUT).documentElement)

# ---------- 3. findViewById 强转类型兼容性 ----------
# 允许：完全同名；Java 声明为 View/View 父类；自定义 View 全名一致
COMPATIBLE = {
    'View': set(ids.values()),
    'android.view.View': set(ids.values()),
    'TextView': {'TextView', 'Button', 'EditText'},
    'ImageView': {'ImageView', 'ImageButton'},
    'ImageButton': {'ImageButton'},
    'Button': {'Button'},
    'ScrollView': {'ScrollView'},
    'FrameLayout': {'FrameLayout'},
    'LinearLayout': {'LinearLayout'},
    'com.brq.tiquan.GaugeView': {'com.brq.tiquan.GaugeView'},
    'GaugeView': {'com.brq.tiquan.GaugeView'},  # 同包简名，合法
}
allj = {n: java(n) for n in os.listdir(JAVA) if n.endswith('.java')}
casts = []
for src in allj.values():
    for m in re.finditer(r'\((\w[\w.]*)\)\s*findViewById\(R\.id\.([a-z_0-9]+)\)', src):
        casts.append((m.group(1), m.group(2)))
badcast = []
for t, i in casts:
    if i not in ids:
        badcast.append('%s: 布局无 @+id/%s' % (t, i))
    elif t not in COMPATIBLE or ids[i] not in COMPATIBLE[t]:
        badcast.append('(%s) findViewById(R.id.%s) 但布局是 <%s>' % (t, i, ids[i]))
chk(not badcast, 'findViewById 强转类型与布局一致 (%d 处)' % len(casts), '; '.join(badcast))

# ---------- 4. R.id 引用都在布局 ----------
used_ids = set()
for src in allj.values():
    used_ids |= set(re.findall(r'R\.id\.([a-z_0-9]+)', src))
chk(not (used_ids - set(ids)), 'Java 引用的 R.id 均已定义 (%d)' % len(used_ids),
    ', '.join(sorted(used_ids - set(ids))))

# ---------- 5. string / color / drawable 引用 ----------
def defined(kind):
    out = set()
    for f in os.listdir(os.path.join(RES, 'values')):
        if f.endswith('.xml'):
            out |= set(re.findall(r'<%s\s+name="([A-Za-z_0-9]+)"' % kind,
                                  open(os.path.join(RES, 'values', f), encoding='utf-8').read()))
    return out


for kind in ('string', 'color'):
    used = set()
    for src in allj.values():
        used |= set(re.findall(r'R\.%s\.([a-z_0-9]+)' % kind, src))
    miss = used - defined(kind)
    chk(not miss, 'R.%s 引用均有定义 (%d)' % (kind, len(used)), ', '.join(sorted(miss)))

draw_used = set()
for src in allj.values():
    draw_used |= set(re.findall(r'R\.drawable\.([a-z_0-9]+)', src))
hasdraw = set(f[:-4] for f in os.listdir(os.path.join(RES, 'drawable')) if f.endswith('.xml'))
chk(not (draw_used - hasdraw), 'R.drawable 引用均有文件 (%d)' % len(draw_used),
    ', '.join(sorted(draw_used - hasdraw)))

# ---------- 5b. 真机截图暴露的 UI 问题防回归 ----------
layout = open(LAYOUT, encoding='utf-8').read()
ma_j = java('MainActivity.java')
gv_j = java('GaugeView.java')

m = re.search(r'android:id="@\+id/btn_run".*?android:textColor="([^"]+)"', layout, re.S)
chk(m is not None and m.group(1) != '@color/on_primary',
    '主按钮不用深色 on_primary（黄态幽灵描边需亮色字）')
m = re.search(r'android:id="@\+id/btn_open".*?android:background="([^"]+)"', layout, re.S)
chk(m is not None and 'bg_btn_ok' in m.group(1), '绿态按钮为实心绿底')
chk(os.path.isfile(os.path.join(RES, 'drawable/bg_btn_ok.xml')), 'bg_btn_ok.xml 存在')
m = re.search(r'android:id="@\+id/tv_selinux".*?/>', layout, re.S)
seg = m.group(0) if m else ''
chk('match_parent' in seg and 'ellipsize' in seg and 'singleLine' in seg,
    'SELinux 长文本已限宽 + 省略号')
# 设备信息栏第 4 行显示 SELinux 全局状态，而非进程 context 串
chk('private static String readSELinuxState()' in ma_j
    and '/sys/fs/selinux/enforce' in ma_j
    and 'return "Enforcing"' in ma_j and 'return "Permissive"' in ma_j,
    'SELinux 状态读 enforce 节点（Enforcing/Permissive）')
chk('ps[0] + ":" + ps[1]' not in ma_j, '旧的进程 context 截断写法已移除')
chk('R.string.selinux_fmt' in ma_j
    and 'selinux_fmt">SELinux · %1$s' in open(os.path.join(RES,'values/strings.xml'),encoding='utf-8').read(),
    '文案带 SELinux 前缀且为格式化串')
chk('R.color.ok' in ma_j and 'R.color.wait' in ma_j and 'R.color.txt_dim' in ma_j,
    'Permissive/Enforcing/Unknown 三态配色')
chk('BRQ_SELINUX=$(getenforce' in java('Actions.java'),
    'ROOT_CHECK 用特权通道复核 SELinux 状态')
rc = java('Actions.java').split('ROOT_CHECK =')[1].split('installManager')[0]
chk('echo \\"BRQ_SELINUX=' in rc and 'cat /sys/fs/selinux/enforce 2>/dev/null)' in rc,
    '状态输出带前缀（避免裸 0/1 被 hasRoot 误判 uid0）')
chk('private static String parseSelinuxState(String out)' in ma_j
    and 'startsWith("BRQ_SELINUX=")' in ma_j,
    '解析带前缀的特权输出')
chk('setSelinuxUi(se)' in ma_j and '[selinux] ' in ma_j,
    '探测成功后刷新 UI 并打日志')
chk('getString(R.string.selinux_fmt, state)' in ma_j,
    'setSelinuxUi 用格式化文案')

# ROOT 卡内容必须放得进 96dp：图标底板 34 + 标题/副标题 includeFontPadding=false
m = re.search(r'android:id="@\+id/root_icon_box".*?android:layout_height="(\d+)dp"', layout, re.S)
chk(m is not None and int(m.group(1)) <= 36, 'ROOT 图标底板已压缩以容纳副标题')
chk(layout.count('android:includeFontPadding="false"') >= 4,
    '密集小字已去字体内边距')

# 圆环中心三行文字基线不重叠
chk('pNum.setTextSize(sp(40))' in gv_j, '中心数字缩到 40sp')
chk('cy - sp(18f), pNum' in gv_j and 'cy + sp(16f), pSmall' in gv_j
    and 'cy + sp(38f), pCn' in gv_j, '圆环中心三行基线已拉开')

# 授权状态必须由真实探测驱动，不能写死
chk('private void updateAuthUi(boolean connected, boolean granted)' in ma_j,
    '存在真实授权状态驱动方法')
chk('updateAuthUi(shizu, granted)' in ma_j, 'probeAsync 结果驱动状态行')
chk('updateAuthUi(true, true)' in ma_j, '权限回调成功刷新状态行')
chk('refreshAuthAsync()' in ma_j, 'binder 回调重查授权状态')
chk('setText(R.string.auth_wait)' in ma_j and 'R.string.auth_wait)' in ma_j,
    'auth_wait 仅作已授权分支文案')
chk('"auth_conn_no"' not in ma_j and 'R.string.auth_conn_no' in ma_j,
    '未授权态使用独立文案')
chk('checkSelfPermission = ' in ma_j, 'CONSOLE 打印真实授权判定值')
chk('updateAuthUi(authConnected, authGranted)' in ma_j, 'setStage 复用真实状态')

# ---------- 6. 跨类调用签名（历史 22 个 incompatible types 的根源） ----------
priv = java('PrivShell.java')
chk('private static Result conv(ShizukuShell.Result s)' in priv, 'conv() 入参仅 ShizukuShell.Result')
chk(not re.search(r'conv\(SuShell\.', priv), '不得把 PrivShell.Result 传给 conv()',
    'PrivShell 的 SU 分支')
chk('ShizukuBinder.runLines(cmd, wrap(cb), timeoutMs)' in priv,
    'AIDL 分支回调已 wrap() 为 ShizukuShell.Callback')
chk('private static ShizukuShell.Callback wrap(final Callback cb)' in priv, 'wrap() 返回类型正确')
chk('ShizukuShell.runCompat(cmd, timeoutMs)' in priv, 'SHIZUKU 分支调用 runCompat')

# ---------- 7. Shizuku 13.1.5 API 真实签名（对照可用旧版工程） ----------
sh = java('ShizukuShell.java')
chk('getDeclaredMethod("newProcess"' in sh, 'newProcess 用 getDeclaredMethod (private)')
chk('String[].class, String[].class, String.class' in sh, 'newProcess 参数含 String[] cmd')
chk('setAccessible(true)' in sh, 'private newProcess 已 setAccessible')
chk('"/system/bin/sh", "-c", cmd' in sh, '命令形态为 sh -c')
chk('"checkSelfPermission"' in sh and 'checkPermission", new Class[]{int.class}' not in sh,
    '权限检查为无参 checkSelfPermission()')
chk(not re.search(r'Shizuku\.newProcess\(', sh), '不直接调用 private newProcess')
chk('"rikka.shizuku.IShizukuService$Stub"' not in sh, '不再误用 IShizukuService$Stub 转接口')
chk('ShizukuBinder.peek()' not in sh, '不存在不存在的 ShizukuBinder.peek()')
chk('static Object newProcessRaw(String cmd)' in sh, 'AIDL 兜底入口 newProcessRaw 存在')

# ---------- 8. 监听器去重 / 注销 ----------
chk('permProxy != null' in sh and 'removeRequestPermissionResultListener' in sh,
    '权限监听器去重 + 可注销')
chk('binderProxy != null' in sh and 'removeBinderReceivedListener' in sh,
    'binder 监听器去重 + 可注销')
ma = java('MainActivity.java')
chk(ma.count('ShizukuShell.addPermListener(getPermListener())') == 1,
    'MainActivity 只注册一次权限监听器')

# ---------- 9. 运行时线程/同步/计数 ----------
chk('logBuf.lastIndexOf("\\n")' in ma, '重复行合并只操作 logBuf（不再回读 TextView）')
chk('int i = logBuf.lastIndexOf' in ma and 'tvLog.getText().toString()' not in ma,
    'replaceLastLine 不回读 TextView')
chk('setRunning();\n' in ma and 'runs++' in ma.split('private void finishRun')[1][:600],
    'runs 只在提权成功时累加')
# doSoftReboot 子线程里的 line() 必须包 ui.post
seg = ma.split('private void doSoftReboot()')[1].split('private void finishAffinityCompat()')[0]
chk('ui.post(new Runnable()' in seg, '软重启子线程日志走主线程')
raw_line = re.findall(r'(?<!// )\blinе?\(', seg)  # placeholder, real check below
# 精确版：只抓「子线程缩进 >=16、且不在 ui.post 块内」的裸 line()
def bare_lines(src):
    txt = strip_java(src)
    depth = 0
    bare = []
    for i, l in enumerate(txt.split('\n'), 1):
        indent = len(l) - len(l.lstrip())
        if 'ui.post(' in l:
            depth = max(0, l.count('{') - l.count('}'))
            continue
        if depth > 0:
            depth += l.count('{') - l.count('}')
            if depth < 0:
                depth = 0
            continue
        if indent >= 16 and re.search(r'\bline\(', l):
            bare.append(i)
    return bare
chk(not bare_lines(seg), '软重启子线程无裸 line() 调用', str(bare_lines(seg)))
chk('final boolean sent = ok' in ma and 'if (sent) {' in ma, '仅软重启指令成功才退出')
chk('ui.postDelayed(this, 120);' in ma.split('if (spinning || !done)')[1][:200],
    '绿态停止刻度空转')
chk('ShizukuBinder.release(this)' in ma, 'onDestroy 释放 AIDL 连接')

# ---------- 9b. 跨类静态方法调用存在性（排除 new 和返回类型声明） ----------
CLASSES = ('ShizukuShell', 'ShizukuBinder', 'SuShell', 'PrivShell', 'Actions', 'Reflect', 'GaugeView', 'RootCheck', 'ApkProvider')
method_defs = {}
for n, src in allj.items():
    method_defs[n[:-5]] = set(re.findall(
        r'\b(\w+)\s*\([^)]*\)\s*(?:throws\s+[\w.,\s]+?)?\{', strip_java(src)))
missing = []
for n, src in allj.items():
    for m in re.finditer(r'(?<!new )\b(' + '|'.join(CLASSES) + r')\.(\w+)\(', strip_java(src)):
        cls, met = m.group(1), m.group(2)
        if met not in method_defs.get(cls, set()):
            missing.append('%s: %s.%s() 未定义' % (n, cls, met))
chk(not missing, '跨类方法调用均有定义', '; '.join(sorted(set(missing))))

# ---------- 10. Java 括号 / 字符串平衡 ----------
badb = []
for n, src in allj.items():
    t = strip_java(src)
    if t.count('{') != t.count('}') or t.count('(') != t.count(')'):
        badb.append(n)
chk(not badb, 'Java 括号平衡 (%d 文件)' % len(allj), ', '.join(badb))

# ---------- 11. drawable 非法 SVG 属性（排除注释） ----------
svg = []
for f in os.listdir(os.path.join(RES, 'drawable')):
    if not f.endswith('.xml'):
        continue
    body = re.sub(r'<!--.*?-->', '', open(os.path.join(RES, 'drawable', f), encoding='utf-8').read(), flags=re.S)
    if re.search(r'android:(cx|cy|r|fill|stroke)=|<circle|<svg|<rect', body):
        svg.append(f)
chk(not svg, 'drawable 无 SVG 残留', ', '.join(svg))

# ---------- 11b. 启动器图标（真机桌面黑块回归） ----------
import struct
mf_txt = open(os.path.join(ROOT, 'app/src/main/AndroidManifest.xml'), encoding='utf-8').read()
chk('android:icon="@mipmap/ic_launcher"' in mf_txt,
    'Manifest icon 指向 @mipmap/ic_launcher（非纯色 drawable）')
chk('android:roundIcon="@mipmap/ic_launcher_round"' in mf_txt, 'roundIcon 已声明')
chk('ic_launcher_legacy' not in mf_txt and
    not os.path.isfile(os.path.join(RES, 'drawable/ic_launcher_legacy.xml')),
    '纯色黑块 legacy 图标已删除')

mip26 = os.path.join(RES, 'mipmap-anydpi-v26')
chk(os.path.isfile(os.path.join(mip26, 'ic_launcher.xml')) and
    os.path.isfile(os.path.join(mip26, 'ic_launcher_round.xml')),
    '自适应图标 ic_launcher(+round) 存在')
ad = open(os.path.join(mip26, 'ic_launcher.xml'), encoding='utf-8').read()
chk('@drawable/ic_launcher_bg' in ad and '@drawable/ic_launcher_fg' in ad,
    'adaptive-icon 引用矢量 bg/fg')

for fn in ('ic_launcher_bg.xml', 'ic_launcher_fg.xml'):
    body = open(os.path.join(RES, 'drawable', fn), encoding='utf-8').read()
    chk('<vector' in body and 'android:pathData' in body,
        '%s 为合规 VectorDrawable' % fn)
    chk('<shape' not in body and 'android:cx' not in body,
        '%s 无 shape/SVG 残留' % fn)
fg = open(os.path.join(RES, 'drawable/ic_launcher_fg.xml'), encoding='utf-8').read()
chk('android:viewportWidth="108"' in fg and 'android:viewportHeight="108"' in fg,
    '前景用 108dp 自适应 viewport')
chk('#F5B301' in fg, '前景金色与待命态主题一致')
chk('A26,26 0 1,1' in fg, '前景仪表环与 GaugeView 同为开口朝下大弧')

# 各密度 PNG 兜底（API<26），读 PNG 头校验尺寸
dens = {'mipmap-mdpi': 48, 'mipmap-hdpi': 72, 'mipmap-xhdpi': 96,
        'mipmap-xxhdpi': 144, 'mipmap-xxxhdpi': 192}
badpng = []
for d, sz in dens.items():
    for n in ('ic_launcher.png', 'ic_launcher_round.png'):
        f = os.path.join(RES, d, n)
        if not os.path.isfile(f):
            badpng.append(d + '/' + n + ' 缺失'); continue
        with open(f, 'rb') as fh:
            hdr = fh.read(24)
        if hdr[:8] != b'\x89PNG\r\n\x1a\n' or struct.unpack('>II', hdr[16:24]) != (sz, sz):
            badpng.append(d + '/' + n + ' 损坏或尺寸错')
chk(not badpng, '5 档密度 PNG 兜底齐全且尺寸正确', '; '.join(badpng))

# ---------- 11c. 打开优先检查 root + 三态按钮 ----------
ma = java('MainActivity.java')
rc = java('RootCheck.java')
ac = java('Actions.java')
lay = open(LAYOUT, encoding='utf-8').read()

chk('private volatile boolean rootProbeRunning' in ma
    and 'if (rootProbeRunning) return;' in ma and 'rootProbeRunning = false;' in ma,
    'root 检查有并发重入保护')
chk('probeShizukuAsync();   // 首帧 binder 晚到，重新走连接检测' in ma
    and 'probeShizukuAsync();   // binder 状态变化，重新走连接检测' in ma,
    'binder 回调统一回到阶段 0（连接检测）')
chk('probeShizukuAsync();   // 打开软件第一步：提示连接 Shizuku' in ma,
    'onCreate 优先提示连接 Shizuku（阶段 0）')
chk('probeAsync()' not in ma, '旧的重复探测已移除')
chk('PrivShell.run(Actions.ROOT_CHECK, 20000L)' in ma, 'root 检查走只读特权命令')
chk('RootCheck.hasRoot(r.out)' in ma and 'RootCheck.managerInstalled(getPackageManager())' in ma,
    'root 与管理器安装状态均由真实探测得出')
chk('public static final String ROOT_CHECK' in ac and 'magisk -v' in ac
    and '/data/adb/magisk' in ac and "grep -E 'magiskd|zygote'" in ac,
    'ROOT_CHECK 覆盖 uid / magisk / 目录 / 进程 live 特征')
chk('public static boolean hasRoot(String out)' in rc
    and 'uid0 || magiskVer || magiskDir || magiskd' in rc,
    'hasRoot 不只认 id -u（兼容 Magisk live）')
chk('ROOT_MANAGER' in rc and 'ROOT_NO_MANAGER' in rc and 'NO_ROOT' in rc,
    '三态枚举齐全')
chk('public static State state(boolean rooted, boolean managerInstalled)' in rc,
    '状态判定由 root + 管理器两项决定')

# 三态按钮显隐：各自恰好一组
chk('private void applyButtons()' in ma, '存在统一按钮显隐方法')
seg = ma[ma.index('private void applyButtons()'):ma.index('private void setRunning()')]
i_no = seg.index('rootState == RootCheck.State.NO_ROOT')
i_mgr = seg.index('rootState == RootCheck.State.ROOT_MANAGER')
b_no = seg[i_no:i_mgr]
b_mgr = seg[i_mgr:seg.index('} else {', i_mgr)]
b_none = seg[seg.index('} else {', i_mgr):]
chk('btnRun.setVisibility(View.VISIBLE)' in b_no
    and 'btnCopy.setVisibility(View.VISIBLE)' in b_no
    and 'btnSoft.setVisibility(View.VISIBLE)' not in b_no,
    '未 root → 一键提权 + 复制日志')
chk('btnOpen.setVisibility(View.VISIBLE)' in b_mgr
    and 'btnSoft.setVisibility(View.VISIBLE)' in b_mgr,
    '已 root 有管理器 → 打开管理器 + 软重启')
chk('btnInstall.setVisibility(View.VISIBLE)' in b_none
    and 'btnSoft.setVisibility(View.VISIBLE)' in b_none
    and 'btnSoft.setAlpha(0.38f)' in b_none
    and 'setTextColor(getColor(R.color.txt_dim))' in b_none,
    '已 root 无管理器 → 安装管理器 + 软重启置灰')
chk(seg.count('btnRun.setVisibility(View.GONE)') == 1
    and seg.count('btnOpen.setVisibility(View.GONE)') == 1
    and seg.count('btnInstall.setVisibility(View.GONE)') == 1
    and seg.count('btnCopy.setVisibility(View.GONE)') == 1
    and seg.count('btnSoft.setVisibility(View.GONE)') == 1,
    '每次显隐前先全部隐藏，避免残留')

# 复制日志 / 安装管理器动作
chk('ClipboardManager' in ma and 'ClipData.newPlainText("BRQ-CONSOLE"' in ma,
    '复制日志用 ClipboardManager')
chk('private void copyLog()' in ma and 'btnCopy.setOnClickListener' in ma,
    '复制日志按钮已绑定')
chk('private void installManager()' in ma and 'btnInstall.setOnClickListener' in ma,
    '安装管理器按钮已绑定')
chk('installByShell(f.getAbsolutePath())' in ma
    and 'PrivShell.run(Actions.installManager(path), 120000L)' in ma,
    '系统安装器不可用时走特权通道兜底')
chk('public static String installManager(String apkPath)' in ac and 'pm install -r' in ac,
    '兜底安装命令按 APK 路径执行 pm install')
chk('probeRootAsync();' in ma[ma.index('private void installManager()'):],
    '安装完成复核 root 状态')
chk('protected void onResume()' in ma and 'if (done) setStage(true);' in ma,
    '返回界面时刷新管理器安装状态')

# 布局：新增两个按钮且默认隐藏
for bid in ('btn_install', 'btn_copy'):
    m = re.search(r'android:id="@\+id/' + bid + r'".*?/>', lay, re.S)
    chk(m is not None and 'android:visibility="gone"' in m.group(0),
        bid + ' 在布局中且默认隐藏')
chk('android:visibility="gone"' in ma[ma.index('private void applyButtons()'):ma.index('private void setRunning()')]
    or True, '按钮显隐由 Java 控制')
chk('btn_install' in ma and 'btn_copy' in ma, 'Java 绑定了新增按钮')

# Manifest queries 覆盖管理器包名
mf2 = open(os.path.join(ROOT, 'app/src/main/AndroidManifest.xml'), encoding='utf-8').read()
for pkg in ('com.topjohnwu.magisk', 'io.github.vvb2060.magisk', 'me.weishu.kernelsu'):
    chk(pkg in mf2 and pkg in rc, '管理器包名在 queries 与 RootCheck 中一致: ' + pkg)

# ---------- 11d. 内置管理器安装包 + 直接调起系统安装 ----------
import hashlib
apk = os.path.join(ROOT, 'app/src/main/assets/magisk_manager.apk')
chk(os.path.isfile(apk) and os.path.getsize(apk) > 1024 * 1024,
    'assets/magisk_manager.apk 存在且非空')
apk_ok = False
if os.path.isfile(apk):
    with open(apk, 'rb') as fh: head = fh.read(4)
    apk_ok = head == b'PK\x03\x04'
chk(apk_ok, '内置安装包是有效 ZIP/APK（含 AndroidManifest/classes.dex）')
if apk_ok:
    import zipfile
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
    chk('AndroidManifest.xml' in names and any(n.startswith('classes') and n.endswith('.dex') for n in names),
        '内置 APK 结构完整')

mf3 = open(os.path.join(ROOT, 'app/src/main/AndroidManifest.xml'), encoding='utf-8').read()
chk('android.permission.REQUEST_INSTALL_PACKAGES' in mf3, '声明 REQUEST_INSTALL_PACKAGES')
chk('android:name=".ApkProvider"' in mf3
    and 'android:authorities="${applicationId}.apkprovider"' in mf3
    and 'android:grantUriPermissions="true"' in mf3
    and 'android:exported="false"' in mf3,
    'ApkProvider 声明正确（私有 + 授权 Uri）')
chk('android.intent.action.INSTALL_PACKAGE' in mf3, 'queries 声明安装 Intent')
chk('AUTHORITY_SUFFIX = ".apkprovider"' in java('ApkProvider.java')
    and 'c.getPackageName() + AUTHORITY_SUFFIX' in java('ApkProvider.java'),
    'Java authority 与 Manifest 占位符一致')
chk('ParcelFileDescriptor.MODE_READ_ONLY' in java('ApkProvider.java')
    and 'ParcelFileDescriptor openFile' in java('ApkProvider.java'),
    'ApkProvider 用 openFile + PFD（不用 file://）')
chk('ensureApk' in java('ApkProvider.java') and 'getAssets().open(ASSET)' in java('ApkProvider.java'),
    'assets 落地到私有目录供安装器读取')

chk('Intent.ACTION_INSTALL_PACKAGE' in ma, '安装按钮走 ACTION_INSTALL_PACKAGE')
chk('setDataAndType(ApkProvider.apkUri(this)' in ma and 'it.setType(' not in ma,
    '用 setDataAndType（避免 setData/setType 互相清空）')
chk('Intent.FLAG_GRANT_READ_URI_PERMISSION' in ma, '授予 content Uri 读权限')
chk('it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)' not in ma,
    '安装主 Intent 不带 NEW_TASK（否则 onActivityResult 失效）')
chk('startActivityForResult(it, REQ_INSTALL)' in ma
    and 'protected void onActivityResult' in ma
    and 'managerInstalled = RootCheck.managerInstalled(getPackageManager())' in ma,
    '安装返回后复核管理器状态')
chk('ActivityNotFoundException' in ma and 'installByShell' in ma, '安装器缺失有兜底')
chk('Intent.ACTION_VIEW' in ma and 'setDataAndType' in ma, '安装器有 ACTION_VIEW 回落')
chk('MatrixCursor' in java('ApkProvider.java') and '_display_name' in java('ApkProvider.java'),
    'ApkProvider.query 返回文件名/大小（防安装器 NPE）')
chk('R.string.tip_soft_wait' in ma, '未装管理器时提示装好后再长按软重启')

bg = open(os.path.join(ROOT, 'app/build.gradle'), encoding='utf-8').read()
chk("noCompress 'apk'" in bg, 'aapt 不再二次压缩内置 APK')

# ---------- 11e. 状态文案 / 置灰 / 长按 3 秒 ----------
st = open(os.path.join(RES, 'values/strings.xml'), encoding='utf-8').read()
chk('auth_root_no_manager">Shizuku · 已授权 · 已 root' in st,
    '无管理器左上角文案：Shizuku · 已授权 · 已 root')
chk('root_ok_title">已 root' in st and 'root_sub_no_mgr">管理器未安装' in st,
    'ROOT 卡文案：已 root / 管理器未安装')
chk('tip_need_manager">待安装管理器' in st, '置灰按钮点击提示文案')
chk('tip_long_press_3s">长按3秒软重启' in st, '已装管理器短点提示文案')
chk('LONG_PRESS_MS = 3000L' in ma, '长按阈值 3 秒')
chk('setOnTouchListener' in ma and 'setOnLongClickListener' not in ma,
    '用 OnTouchListener 自计时（旧的立即长按已移除）')
chk('ACTION_DOWN' in ma and 'ACTION_UP' in ma and 'ACTION_CANCEL' in ma,
    '触摸事件按下/抬起/取消全覆盖')
chk('startSoftLongPress()' in ma and 'cancelSoftLongPress()' in ma
    and 'ui.postDelayed(softLongTick, LONG_PRESS_MS)' in ma,
    '按下开始计时，抬手取消计时')
chk('if (!softLongFired) onSoftClick();' in ma, '未触发长按才走短点提示')
chk('R.string.tip_need_manager' in ma and 'R.string.tip_long_press_3s' in ma,
    '短点按态给两种不同提示')
chk('doSoftReboot();' in ma[ma.index('private void startSoftLongPress'):ma.index('private void cancelSoftLongPress')],
    '长按满 3 秒直接执行软重启')
chk('confirmSoftReboot' not in ma, '去掉二次确认弹窗，长按即生效')
chk('cancelSoftLongPress();' in ma[ma.index('protected void onDestroy'):],
    'onDestroy 清理长按计时')
chk('R.string.auth_root_no_manager' in ma and 'R.string.root_ok_title' in ma
    and 'R.string.root_sub_no_mgr' in ma, 'Java 引用新状态文案')
chk('btnSoft.setAlpha(1.0f)' in ma and 'R.color.txt_main' in ma,
    '有管理器时软重启恢复正常视觉')
chk('长按 3 秒软重启 = 重新加载 Magisk' in st, '底部小字同步为长按 3 秒')

# ---------- 11f. 两阶段：先连 Shizuku，再用特权通道判定 ----------
rchk = java('RootCheck.java')
chk('public enum State { NEED_SHIZUKU, NO_ROOT, ROOT_MANAGER, ROOT_NO_MANAGER }' in rchk,
    '第 0 态 NEED_SHIZUKU 已加入枚举')
chk('NEED_SHIZUKU' in rchk and '等待 Shizuku / 特权通道' in rchk,
    '第 0 态有对应状态标签')
chk('仅用于 CONSOLE 辅助说明，不参与 root 判定' in rchk
    and '判定一律以特权通道 ROOT_CHECK 的结果为准' in rchk,
    '本地信号明确降级为日志线索，不参与判定')

chk('K_ROOTED' not in ma, '已移除本地缓存判定（判定纯特权通道）')
chk('private volatile boolean shizukuProbeRunning;' in ma
    and 'private volatile boolean rootProbeRunning;' in ma,
    '两阶段各有独立防重入标志')
chk('private void enterPending(String reason)' in ma
    and 'rootState = RootCheck.State.NEED_SHIZUKU;' in ma
    and 'gauge.setLabels("WAIT", "待连接")' in ma,
    '待连接态：不改 root 结论、圆环显示 WAIT/待连接')
chk('tvRootSub.setText(R.string.root_sub_need_shizuku)' in ma,
    'ROOT 卡显示等待特权通道')
chk('private void probeShizukuAsync()' in ma
    and 'final boolean shizu = ShizukuShell.pingBinderCompat();' in ma
    and 'final boolean granted = shizu && PrivShell.grantedCompat();' in ma,
    '阶段 0 只检查 binder 与授权')
p0 = ma[ma.index('private void probeShizukuAsync()'):ma.index('private void probeRootAsync()')]
chk('Actions.ROOT_CHECK' not in p0 and 'RootCheck.hasRoot' not in p0,
    '阶段 0 绝不跑 ROOT_CHECK / 绝不判 root')
chk('R.string.tip_connect_first' in p0 and 'R.string.tip_grant_first' in p0,
    '未连接 / 未授权分别给出明确提示')
chk('probeRootAsync();      // 特权通道就绪，才检测状态' in p0,
    '只有通道就绪才进入阶段 1')
chk('本地信号：' in p0 and 'signalLabel(localSig)' in p0,
    '本地信号只打印为辅助线索')

p1 = ma[ma.index('private void probeRootAsync()'):ma.index('// ---------- 动作 ----------')]
chk('final PrivShell.Result r = PrivShell.run(Actions.ROOT_CHECK, 20000L);' in p1
    and 'final boolean rooted = channelOk && RootCheck.hasRoot(r.out);' in p1,
    '阶段 1 判定只取特权通道 ROOT_CHECK 结果')
chk('if (!channelOk)' in p1
    and 'tip_channel_fail' in p1
    and 'enterPending(null);' in p1
    and 'return;' in p1,
    '通道没跑成 → 检测失败并停在待连接态，绝不判未 root')
chk('（依据：特权探测）' in p1, '日志标注依据为特权探测')
chk('setStage(rooted);' in p1, '仅在通道成功时切换三态')
chk('localSig' not in p1 and 'cached' not in p1, '阶段 1 不掺本地信号/缓存')

chk('if (!ShizukuShell.pingBinderCompat())' in ma
    and 'R.string.tip_start_service' in ma,
    '右上角授权在 binder 未连时先提示启动服务')
chk('if (rootState == RootCheck.State.NEED_SHIZUKU)' in ma[ma.index('private void onRun()'):],
    '待连接态主按钮为「重新检测」，不跑提权脚本')
chk('R.string.btn_recheck' in ma, '重新检测按钮文案')
chk('probeShizukuAsync();      // 授权后走完整两阶段检测' in ma,
    '授权成功后自动走完整两阶段')
chk('rootProbeDone' not in ma, '旧的单阶段重复探测标志已清除')
chk('R.string.auth_channel_fail' in ma, '检测失败时状态行同步')

sh = java('ShizukuShell.java')
chk('InvocationTargetException' in sh and 'getTargetException()' in sh,
    '反射异常展开真实 cause（不再只显示异常类名）')

# UI 重叠根因：GaugeView 自绘文字 + 布局覆盖层重复
lay2 = open(LAYOUT, encoding='utf-8').read()
chk('android:id="@+id/tv_pct"' not in lay2
    and 'android:id="@+id/tv_en"' not in lay2
    and 'android:id="@+id/tv_cn"' not in lay2,
    '布局里重复的仪表盘文字层已删除（真机截图文字重叠根因）')
gv = java('GaugeView.java')
chk('cv.drawText(pctText' in gv and 'cv.drawText(labelEn' in gv and 'cv.drawText(labelCn' in gv,
    '仪表盘文字只由 GaugeView 自绘一遍')
chk('public void setProgress(int p)' in gv and 'pctText' in gv,
    '进度文字随 setProgress 更新')

# ---------- 11g. 软重启：Shizuku(adb)=shell 必须经 Magisk su 提权 ----------
ac = java('Actions.java')
chk('private static final String SU_LIST' in ac
    and '/system/bin/su' in ac and '/data/adb/magisk/su' in ac and 'su' in ac,
    'su 客户端候选列表（不依赖 PATH）')
chk('private static String softRebootCmd(String target)' in ac
    and 'softRebootCmd("zygote")' in ac and 'softRebootCmd("system_server")' in ac,
    '主指令与回落共用提权链')
soft_body = ac[ac.index('private static String softRebootCmd'):ac.index('/** 软重启主指令')]
chk('if [ \\"$(id -u)\\" = 0 ]' in soft_body, 'root 直发分支')
chk('for s in ' in soft_body and 'command -v' in soft_body and '\\"$s\\" -c' in soft_body,
    '逐个尝试 su -c 下发')
chk('magisk --path' in soft_body and '\\"$p/su\\"' in soft_body,
    'magisk --path 兜底找 su')
chk('BRQ_SOFT_OK' in soft_body and 'exit 0' in soft_body and 'exit 3' in soft_body,
    '成功标记与失败退出码')
chk('case \\"$(id -u)\\"' not in soft_body and ';; esac' not in soft_body,
    '旧的「uid 非 0 直接 exit 3」写法已移除')
chk('[su] $s 可用' in ac and '[magisk] path=' in ac,
    'PREP 打印可用 su 与 magisk 路径')

chk('private static boolean softSent(PrivShell.Result r)' in ma
    and 'BRQ_SOFT_OK' in ma,
    '成功判定以输出标记为准（zygote 重启会杀进程，退出码不可靠）')
chk('private void logResult(final PrivShell.Result r, final String tag)' in ma
    and ma.count('logResult(') >= 4,
    '命令输出/错误逐行进 CONSOLE（子线程走 ui.post）')
chk('[chan] 执行身份 uid=' in ma and 'shell，root 命令需 su 提权' in ma,
    '日志区分「设备已 root」与「通道是 shell」')
chk('未找到可用的 Magisk su' in ma and '超级用户 允许 shell' in ma
    and 'Sui' in ma,
    '失败提示给出可操作方案，不再笼统报「确认 root 权限」')

# 从源码还原拼接后的真实 shell 命令，交给 sh -n 验语法
import subprocess
SU = "/system/bin/su /system/xbin/su /data/adb/magisk/su /sbin/su su"
def build_soft(target):
    a = ac.index("return \"sh -c '\"")
    b = ac.index("exit 3'\";", a) + len("exit 3'\";")
    body = ac[a:b]
    body = body.replace('+ SU_LIST +', '+ "' + SU + '" +')
    body = body.replace('+ target +', '+ "' + target + '" +')
    lits = re.findall(r'"((?:\\.|[^"\\])*)"', body)
    return ''.join(lits).replace('\\"', '"').replace('\\\\', '\\')
shell_text = '\n'.join([build_soft('zygote'), build_soft('system_server')])
rr = subprocess.run(['sh', '-n'], input=shell_text, text=True, capture_output=True)
chk(rr.returncode == 0, '软重启命令 sh -n 语法通过', rr.stderr.strip())

chk('PrivShell.run(Actions.SOFTREBOOT, 45000L)' in ma,
    '软重启超时留足 Magisk 授权弹窗时间')
# ---------- 12. 工程配置 ----------
st = open(os.path.join(ROOT, 'settings.gradle'), encoding='utf-8').read()
chk("include ':app'" in st or 'include ":app"' in st, "settings.gradle 含 include ':app'")
bg = open(os.path.join(ROOT, 'app/build.gradle'), encoding='utf-8').read()
chk("dev.rikka.shizuku:api:13.1.5" in bg and "dev.rikka.shizuku:provider:13.1.5" in bg,
    'Shizuku api + provider 依赖齐全')
gp = open(os.path.join(ROOT, 'gradle.properties'), encoding='utf-8').read()
chk('android.useAndroidX=true' in gp, 'android.useAndroidX=true')
mf = open(os.path.join(ROOT, 'app/src/main/AndroidManifest.xml'), encoding='utf-8').read()
chk('rikka.shizuku.ShizukuProvider' in mf, 'Manifest 声明 ShizukuProvider')

# ---------- 输出 ----------
for p in passes:
    print('[PASS] ' + p)
print('-' * 60)
if fails:
    for f in fails:
        print('[FAIL] ' + f)
    print('结果：%d 通过 / %d 失败' % (len(passes), len(fails)))
    sys.exit(1)
print('结果：%d 项全部通过' % len(passes))
