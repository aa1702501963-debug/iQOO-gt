#!/usr/bin/env python3
# 静态检查：卡片建了必须挂到界面上，别再有「建成但没 addView」的隐身控件。
# 只在方法体内部判断：有 addView(名 或 return 名 就算挂上了。
import re, sys, glob

roots = ['app/src/main/java/com/iqoogt/app/ui', 'app/src/main/java/com/iqoogt/app']
files = sorted(set(sum([glob.glob(r + '/*.java') for r in roots], [])))
bad = []

for f in files:
    src = open(f, encoding='utf-8').read()
    lines = src.split('\n')
    # 方法切分：缩进 4 空格的签名行 -> 缩进 4 空格的 }
    i = 0
    while i < len(lines):
        if re.match(r'^    (public|private|protected|static|final).*\($|^    (public|private|protected|static|final).*\)\s*\{$', lines[i]):
            start = i
            depth = 0
            j = i
            while j < len(lines):
                depth += lines[j].count('{') - lines[j].count('}')
                if depth == 0 and j > start:
                    break
                j += 1
            body = '\n'.join(lines[start:j + 1])
            for m in re.finditer(r'LinearLayout\s+(\w+)\s*=\s*Ui\.(cardTitled|card)\(', body):
                name = m.group(1)
                if re.search(r'addView\(\s*' + name + r'\b', body) or \
                   re.search(r'return\s+' + name + r'\s*;', body):
                    continue
                bad.append((f, start + 1, name))
            i = j + 1
            continue
        i += 1

if bad:
    for f, ln, name in bad:
        print('未挂载的卡片：%s:%d  %s' % (f, ln, name))
    sys.exit(1)
print('视图检查通过：所有卡片都已挂载')
