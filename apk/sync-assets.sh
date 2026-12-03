#!/usr/bin/env bash
# =============================================================
# 把仓库里的 webroot/ 与模块脚本同步进 APK 的 assets/
# -------------------------------------------------------------
# 每次改完前端或脚本都必须跑一次，否则打出来的 APK 里还是旧页面。
# 唯一需要特殊处理的是 index.html 的 MODDIR 候选顺序：
#   · 模块版（仓库 webroot/index.html）优先 /data/adb/modules/iqoo_gt
#   · APK 版（assets 里这份）优先 /data/adb/iqoo_gt_app
# 这里在复制后自动把 APK 版的首项换过去，不用再手工改。
# =============================================================
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
DST="$HERE/app/src/main/assets"

[ -d "$ROOT/webroot" ] || { echo "找不到 webroot：$ROOT/webroot"; exit 1; }

rm -rf "$DST/webroot"
mkdir -p "$DST/webroot"
cp -a "$ROOT/webroot/." "$DST/webroot/"

# APK 版把脚本目录首选指向自己释放的目录
python3 - "$DST/webroot/index.html" <<'PY'
import re, sys
p = sys.argv[1]
s = open(p, encoding="utf-8").read()
m = re.search(r"var cands = \[(.*?)\];", s, re.S)
if not m:
    print("警告：index.html 里没找到 cands，跳过 MODDIR 调整")
    sys.exit(0)
items = re.findall(r"'([^']+)'", m.group(1))
want = "/data/adb/iqoo_gt_app"
if want in items:
    items.remove(want)
    items.insert(0, want)
body = "".join("      '%s',\n" % i for i in items).rstrip(",\n") + "\n"
new = "var cands = [\n" + body + "    ];"
s = s[:m.start()] + new + s[m.end():]
open(p, "w", encoding="utf-8").write(s)
print("MODDIR 首项 -> " + want)
PY

# 模块脚本（lib/ctl/daemon/service/customize/...）
if [ -d "$ROOT/ext" ] || [ -f "$ROOT/lib.sh" ]; then
  mkdir -p "$DST/module"
  for f in lib.sh ctl.sh daemon.sh service.sh customize.sh uninstall.sh release-bg.sh policies.jq module.prop; do
    [ -f "$ROOT/$f" ] && cp -a "$ROOT/$f" "$DST/module/$f"
  done
  for d in ext profiles; do
    if [ -d "$ROOT/$d" ]; then
      rm -rf "$DST/module/$d"
      mkdir -p "$DST/module/$d"
      # 运行时目录（ext/run）不进包，否则会把设备的临时文件打进安装包
      (cd "$ROOT" && tar -cf - --exclude='run' "$d" 2>/dev/null) | (cd "$DST/module" && tar -xf -)
    fi
  done
  echo "模块脚本已同步"
fi

echo "完成：$DST"
