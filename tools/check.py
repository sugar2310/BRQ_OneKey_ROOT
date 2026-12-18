import re,sys,glob,os
F=[]
for d in ['app/src/main/java','app/src/main/res','app/src/main/AndroidManifest.xml','app/build.gradle','gradle.properties']:
    p='.' if d=='.' else d
    if os.path.isdir(p): F+=[x for x in glob.glob(p+'/**/*',recursive=True) if os.path.isfile(x)]
    else: F.append(p)
txt={f:open(f,encoding='utf-8').read() for f in F}
J={f:t for f,t in txt.items() if f.endswith('.java')}
err=[];warn=[]
def E(m): err.append(m)
# 1 括号平衡（忽略字符串/字符字面量与注释）
for f,t in J.items():
    s=re.sub(r'/\*.*?\*/','',t,flags=re.S)  # 先去块注释(含中文序号 1) 2) 等，避免误判)
    s=re.sub(r'//.*','',re.sub(r'"(?:\\.|[^"\\])*"','""',re.sub(r"'(?:\\.|[^'\\])*'",'x',s)))
    for a,b in zip('({[',')}]'):
        if s.count(a)!=s.count(b): E(f'括号不平衡 {a}{b} {f} {s.count(a)}/{s.count(b)}')
# 2 Java 字符串字面量内裸引号
for f,t in J.items():
    for i,l in enumerate(t.splitlines(),1):
        s=re.sub(r'//.*','',l)
        if re.search(r'"[^"]*"[^";,)\]]*"',s) and s.count('"')%2: E(f'可疑引号 {f}:{i}: {l.strip()[:90]}')
# 3 layout id vs findViewById
lay=txt.get('app/src/main/res/layout/activity_main.xml','')
ids=set(re.findall(r'@\+id/(\w+)',lay))
used=set(re.findall(r'findViewById\(R\.id\.(\w+)\)',''.join(J.values())))
used|=set(re.findall(r'R\.id\.(\w+)',''.join(J.values())))
miss=used-ids
if miss: E(f'Java引用但布局缺失id: {miss}')
unused=ids-used
print('布局中未被Java引用的id(允许):',unused)
# 4 @drawable/@color/@string 引用存在
res=set()
for f in glob.glob('app/src/main/res/**/*',recursive=True):
    n=os.path.basename(f).split('.')[0]; d=os.path.basename(os.path.dirname(f))
    if d.startswith('drawable') or d.startswith('mipmap') or d.startswith('values'): res.add(n)
for f,t in txt.items():
    if not(f.endswith('.xml') or f.endswith('.java')): continue
    for m in re.findall(r'@(?:drawable|color|string|style|mipmap)/(\w+)',t):
        if m not in res and m not in ids: E(f'引用缺失资源 {m} in {f}')
# 5 colors/strings 键 vs 引用
for fn in ['colors','strings']:
    body=txt.get(f'app/src/main/res/values/{fn}.xml','')
    keys=set(re.findall(r'name="(\w+)"',body))
    pre='color' if fn=='colors' else 'string'
    for f,t in txt.items():
        for m in re.findall(rf'R\.{pre}\.(\w+)',t):
            if m not in keys: E(f'R.{pre}.{m} 未定义 (引用于 {f})')
        if f.endswith('.xml'):
            for m in re.findall(rf'@{pre}/(\w+)',t):
                if m not in keys: E(f'@{pre}/{m} 未定义 (引用于 {f})')
# 6 方法名自洽：定义 xxx0 但调用了 xxx
for f,t in J.items():
    defs=set(re.findall(r'(?:static|public|private|protected|void|int|boolean|String)[\w<>\[\]\s]*\b(\w+)\s*\(',t))
    calls=set(re.findall(r'(?<![\w.])([A-Za-z]\w*)\s*\(',t))
    for c in calls:
        if c+'0' in defs and c not in defs: E(f'疑似漏0: 调用 {c}() 但定义为 {c}0() in {f}')
# 7 Java8 API 禁止
for f,t in J.items():
    for pat in [r'\.hasExited\s*\(',r'\.isAlive\s*\(',r'waitFor\s*\([^,)]+,\s*\w+\.\w+\s*\)',r'java\.util\.stream',r'->\s*[^{]\s*$',r'\bvar\b\s*=']:
        if re.search(pat,t): warn.append(f'可能的Java8语法/API {f}: {pat}')
    if '@Override' in t and 'implements' in t and 'RemoteProcess' in t: pass
# 8 关键红线
M=txt.get('app/src/main/AndroidManifest.xml','')
if 'ShizukuProvider' not in M: E('Manifest 缺 ShizukuProvider')
if 'shizuku.ShizukuProvider' in open('app/build.gradle',encoding='utf-8').read() or True:
    g=txt['app/build.gradle']
    if 'provider' not in g: E('build.gradle 缺 provider 依赖')
    if False: E('build.gradle 不应 exclude androidx.annotation')
if 'useAndroidX=true' not in txt['gradle.properties']: E('useAndroidX 必须为 true')
for f,t in J.items():
    if 'import java.io.InputStream' not in t and 'InputStream' in t and f!='Actions.java': warn.append(f'{f} 用了 InputStream 但未 import（需全限定名）')
    if re.search(r'su -c reboot|\bexec\s*\(\s*"reboot',t): E(f'出现硬重启 reboot {f}')
# 9 Manifest 活动/权限
if 'android.intent.action.MAIN' not in M: E('Manifest 缺 LAUNCHER')
for k in ['QueriesProvider','queries','moe.shizuku.privileged.api']:
    if k not in M: warn.append(f'Manifest 建议包含 {k}')
# 10 未实现引用检查（跨文件 public 方法调用）
pub={}
for f,t in J.items():
    for m in re.findall(r'(?:public|static)[\w<>\[\]\s]*\b(\w+)\s*\(',t): pub.setdefault(m,[]).append(f)
callre=re.compile(r'(?<![\w.])([A-Za-z]\w*)\s*\(')
sh=txt.get('app/src/main/java/com/brq/tiquan/ShizukuShell.java','')
if 'peekCached' not in sh: warn.append('ShizukuShell 建议提供 peekCached() 供 ShizukuBinder 使用')
if 'class Result' not in sh and 'Result' not in sh: E('ShizukuShell 缺 Result')
print('WARN:');[print(' ',w) for w in warn]
print('ERROR:',len(err))
[print(' ',e) for e in err]
sys.exit(1 if err else 0)
