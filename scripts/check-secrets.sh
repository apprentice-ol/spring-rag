#!/usr/bin/env bash
# =============================================================================
# 敏感信息提交检查：公网 IP / 邮箱账号 / 密码 / API key / token
#
# 用法：
#   scripts/check-secrets.sh             # 检查已跟踪 + 未跟踪且未被忽略的文本文件
#   scripts/check-secrets.sh --cached    # 只检查暂存区（pre-commit 用）
#
# 命中即阻断（exit 1）。示例一律用占位（xxx / <占位> / ${VAR} / example / Dev* 假值）。
# 确认是误报时：git commit --no-verify 跳过，或把对应模式加进下方 PLACEHOLDER 白名单。
# =============================================================================
set -uo pipefail

PLACEHOLDER='(xxx|XXX|\$\{|<[A-Za-z一-龥]|dev\.local|DevOnly|DevPg2026|DevRedis2026|DevCh2026|DevMinioSecret2026|lf-[a-z-]*dev|a1b2c3d4|example|changeme|placeholder|dummy|your[_-]|占位|sk-lf-|pk-lf-|git@|base64\(|localhost|=[[:space:]]*null\b|:[[:space:]]*(string|number|boolean|any|undefined)\b|=[[:space:]]*["'"'"'][[:space:]]*["'"'"'])'  # 末项：空串赋值（如 password = ""）非敏感，免误报

# Vben 5 前端模板（frontend-vben/）并入后追加的免报项：模板自带内容，非本项目敏感数据
PLACEHOLDER+='|@[0-9]+\.[0-9]+\.[0-9]+|@v[0-9]'  # 名称@semver 版本（vue@3.5.34、action@v4.4.0）是依赖版本号不是邮箱；@163.com 这类数字域名不再放行
PLACEHOLDER+='|ann\.vben@gmail\.com'  # 模板作者的公开邮箱（README/changeset 等处出现），非本项目账号

# 只扫文本类文件；排除构建产物/依赖/锁文件（误报重灾区）
SCAN_EXT='\.(md|yml|yaml|java|xml|properties|sh|sql|ts|js|vue|json|example|txt|cfg|conf|ini|env[^/]*)$|^\.env'
EXCLUDE='(node_modules/|target/|frontend/dist/|src/main/resources/static/|package-lock\.json|pnpm-lock\.yaml|frontend-vben/\.github/|\.min\.|/dist/)'

if [ "${1:-}" = "--cached" ]; then
  LIST=$(git diff --cached --name-only --diff-filter=ACM 2>/dev/null)
else
  # --cached --others --exclude-standard：已跟踪 + 未跟踪且未被忽略。只写 git ls-files 会漏掉还没 git add 的新目录
  LIST=$(git ls-files --cached --others --exclude-standard 2>/dev/null)
fi

# 过滤出待扫文件（批量 grep，Windows 下逐文件循环太慢）
mapfile -t FILES < <(echo "$LIST" | grep -E "$SCAN_EXT" | grep -vE "$EXCLUDE" | while IFS= read -r f; do [ -f "$f" ] && echo "$f"; done)

# 对 FILES 分块跑一次 grep：文件多时文件名一次全传给 grep 会超 Windows 命令行长度上限，
# grep 报 Argument list too long，报错若像旧写法那样被 2>/dev/null 吞掉就会静默误判「通过」，
# 所以按每批 300 个文件用 xargs 调 grep，并把 grep 的报错追加进 ERR_TMP，扫完统一按出错处理。
scan_files() {
  local status
  printf '%s\n' "${FILES[@]}" | xargs -d '\n' -n 300 sh -c 'grep "$@" 2>>"$ERR_TMP" || true' _ "$@" > "$RAW_OUT"
  # xargs 自己失败（如命令找不到）时输出为空，同样不能当作「无命中」
  status=${PIPESTATUS[1]}
  if [ "$status" -ne 0 ]; then
    echo "xargs 退出码 ${status}" >> "$ERR_TMP"
  fi
}

HITS=0
if [ ${#FILES[@]} -gt 0 ]; then
  RAW_OUT=$(mktemp)
  ERR_TMP=$(mktemp)
  export ERR_TMP
  trap 'rm -f "$RAW_OUT" "$ERR_TMP"' EXIT

  # ① 邮箱账号（@domain 形态）
  scan_files -nHE '[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)+'
  OUT=$(grep -viE "$PLACEHOLDER" "$RAW_OUT")
  if [ -n "$OUT" ]; then
    printf '%s\n' "$OUT" | sed 's|^|邮箱账号 |'
    HITS=1
  fi

  # ② API key / token（sk- / pk- 开头的真实 key 形态）
  scan_files -nHE '(sk|pk)-[A-Za-z0-9]{20,}'
  OUT=$(grep -viE "$PLACEHOLDER" "$RAW_OUT")
  if [ -n "$OUT" ]; then
    printf '%s\n' "$OUT" | sed 's|^|API-key |'
    HITS=1
  fi

  # ③ 密码/密钥/令牌赋值（关键词后跟非占位值；\b 排除 continuationToken 等复合词）
  scan_files -niHE '\b(password|passwd|secret|token|api[_-]?key|access[_-]?key|encryption[_-]?key)\b[[:space:]]*[:=][[:space:]]*[^[:space:]$<{]'
  OUT=$(grep -viE "$PLACEHOLDER" "$RAW_OUT")
  if [ -n "$OUT" ]; then
    printf '%s\n' "$OUT" | sed 's|^|密码/密钥 |'
    HITS=1
  fi

  # ④ 公网 IPv4（排除环回/私网/广播/示例 DNS、占位、以及 -/_ 连接的版本号形态如 jdbc-1.5.5.1）
  scan_files -nHE '\b([0-9]{1,3}\.){3}[0-9]{1,3}\b'
  OUT=$(grep -vE '(127\.|0\.0\.0\.0|10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.|255\.|8\.8\.8\.8|1\.1\.1\.1|x\.x\.x\.x)' "$RAW_OUT" | grep -viE "$PLACEHOLDER" | grep -vE '([-_][0-9]{1,3}\.[0-9]|[Vv]ersion)')
  if [ -n "$OUT" ]; then
    printf '%s\n' "$OUT" | sed 's|^|公网IP |'
    HITS=1
  fi

  # grep 有批次报错时结果不完整，不能当作「通过」
  if [ -s "$ERR_TMP" ]; then
    cat "$ERR_TMP" >&2
    echo "扫描过程出错，结果不可信" >&2
    exit 2
  fi
fi

if [ "$HITS" = "1" ]; then
  echo ""
  echo "❌ 检出疑似敏感信息（真实 IP / 账号 / 密码 / key）。请改为占位（xxx、<占位>、\${VAR}）或移入 .env 后重试。"
  echo "   确认全部为误报：git commit --no-verify"
  exit 1
fi
echo "✅ 敏感信息检查通过（$([ "${1:-}" = "--cached" ] && echo 暂存区 || echo 全部工作区文件)，共 ${#FILES[@]} 个文本文件）"
exit 0
