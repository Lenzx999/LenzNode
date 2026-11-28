#!/system/bin/sh
# ==============================================================================
# LenzNode Android APK — Native Android Service Launcher (Zero PRoot)
# Runs OpenSSH (port 2222) and Node.js panel/server.js directly on Android Bionic.
# ==============================================================================
set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
FILES_DIR="${FILES_DIR:-$(cd "$SCRIPT_DIR/.." && pwd)}"
RUNTIME_ROOT="${RUNTIME_ROOT:-$(cd "$FILES_DIR/.." && pwd)}"
PREFIX="${PREFIX:-$RUNTIME_ROOT/usr}"
HOME="${HOME:-$RUNTIME_ROOT/home}"
TMPDIR="${TMPDIR:-$PREFIX/tmp}"

export PREFIX HOME TMPDIR
export USER="${USER:-lenznode}"
export LD_LIBRARY_PATH="$PREFIX/lib"
export SSL_CERT_FILE="$PREFIX/etc/tls/cert.pem"
export GIT_EXEC_PATH="$PREFIX/libexec/git-core"
export GIT_TEMPLATE_DIR="$PREFIX/share/git-core/templates"
export PATH="$PREFIX/bin:$PREFIX/bin/applets:/system/bin:/system/xbin:${PATH:-}"
export TERM="${TERM:-xterm-256color}"
export LANG="${LANG:-C.UTF-8}"
export LENZ_SUPERVISED=1
export LENZ_APP_MODE="${LENZ_APP_MODE:-android-apk}"
export LENZ_BRIDGE_URL="${LENZ_BRIDGE_URL:-http://127.0.0.1:48080}"
export PANEL_PORT="${PANEL_PORT:-8080}"
export SSH_PORT="${SSH_PORT:-2222}"
export LENZ_SSH_PASS="${LENZ_SSH_PASS:-admin123}"
export LENZ_ENABLE_TUNNEL="${LENZ_ENABLE_TUNNEL:-1}"
export INITIAL_PASSWORD="${INITIAL_PASSWORD:-123456}"
# Pastikan proses user terminal (Bot WA / Next.js) tidak terkena batas memori panel
unset NODE_OPTIONS || true

PANEL_DIR="$HOME/LenzNode/panel"
LOG_DIR="$HOME/LenzNode/logs"
NODE_PID_FILE="$TMPDIR/lenz-node.pid"
SUP_PID_FILE="$TMPDIR/lenz-supervisor.pid"

if [ ! -x "$PREFIX/bin/node" ] || [ ! -f "$PANEL_DIR/server.js" ]; then
  if [ -f "$SCRIPT_DIR/setup-lenznode.sh" ]; then
    sh "$SCRIPT_DIR/setup-lenznode.sh"
  else
    printf '[ERROR] Runtime LenzNode tidak ditemukan di %s\n' "$HOME" >&2
    exit 1
  fi
fi

# Refresh lenz-pkg helper after OTA/APK upgrades
if [ -f "$SCRIPT_DIR/lenz-pkg.js" ]; then
  mkdir -p "$PREFIX/libexec" "$PREFIX/bin"
  cp -f "$SCRIPT_DIR/lenz-pkg.js" "$PREFIX/libexec/lenz-pkg.js"
  chmod 755 "$PREFIX/libexec/lenz-pkg.js"
  cat > "$PREFIX/bin/pkg" << PKGEOF
#!${PREFIX}/bin/sh
exec "${PREFIX}/bin/node" "${PREFIX}/libexec/lenz-pkg.js" "\$@"
PKGEOF
  chmod 755 "$PREFIX/bin/pkg"
  ln -sf "$PREFIX/bin/pkg" "$PREFIX/bin/apt"
  ln -sf "$PREFIX/bin/pkg" "$PREFIX/bin/apt-get"
fi

mkdir -p "$LOG_DIR" "$TMPDIR" "$HOME/workspace" "$PREFIX/etc/ssh" "$PREFIX/var/run"
chmod 1777 "$TMPDIR" 2>/dev/null || true

# Clean stale process from previous session
for _pf in "$NODE_PID_FILE" "$SUP_PID_FILE"; do
  if [ -f "$_pf" ]; then
    _old_pid="$(cat "$_pf" 2>/dev/null || true)"
    if [ -n "$_old_pid" ] && [ "$_old_pid" != "$$" ]; then
      kill -TERM "$_old_pid" 2>/dev/null || true
      sleep 0.2
      kill -KILL "$_old_pid" 2>/dev/null || true
    fi
    rm -f "$_pf" 2>/dev/null || true
  fi
done
printf '%s\n' "$$" > "$SUP_PID_FILE" 2>/dev/null || true

configure_and_start_sshd() {
  if [ ! -x "$PREFIX/bin/sshd" ]; then
    printf '[WARN] sshd tidak ditemukan di %s/bin/sshd, SSH dilewati\n' "$PREFIX"
    return 0
  fi

  chmod 700 "$PREFIX/etc/ssh" 2>/dev/null || true
  if [ ! -s "$PREFIX/etc/ssh/ssh_host_rsa_key" ] || [ ! -s "$PREFIX/etc/ssh/ssh_host_ed25519_key" ]; then
    "$PREFIX/bin/ssh-keygen" -A >/dev/null 2>&1 || true
  fi
  chmod 600 "$PREFIX/etc/ssh"/ssh_host_*_key 2>/dev/null || true
  chmod 644 "$PREFIX/etc/ssh"/ssh_host_*_key.pub 2>/dev/null || true

  SSHD_CFG="$PREFIX/etc/ssh/sshd_config"
  if [ ! -f "$SSHD_CFG" ] || ! grep -q "^Port ${SSH_PORT}$" "$SSHD_CFG" 2>/dev/null || ! grep -q "^PasswordAuthentication yes" "$SSHD_CFG" 2>/dev/null; then
    cat > "$SSHD_CFG" << SSHEOF
Port ${SSH_PORT}
ListenAddress 0.0.0.0
PasswordAuthentication yes
PubkeyAuthentication yes
PermitEmptyPasswords no
PrintMotd yes
PidFile ${PREFIX}/var/run/sshd.pid
Subsystem sftp ${PREFIX}/libexec/sftp-server
SSHEOF
    chmod 600 "$SSHD_CFG" 2>/dev/null || true
  fi

  TARGET_PASS="${LENZ_SSH_PASS:-admin123}"
  if [ -f "$PANEL_DIR/auth-config.json" ] && [ -x "$PREFIX/bin/node" ]; then
    CFG_PASS="$("$PREFIX/bin/node" -e "try{const d=JSON.parse(require('fs').readFileSync('$PANEL_DIR/auth-config.json','utf8'));if(d&&d.password)process.stdout.write(String(d.password));}catch(_){}" 2>/dev/null || true)"
    [ -n "$CFG_PASS" ] && TARGET_PASS="$CFG_PASS"
  fi
  if [ -x "$PREFIX/bin/passwd" ]; then
    printf '%s\n%s\n' "$TARGET_PASS" "$TARGET_PASS" | "$PREFIX/bin/passwd" >/dev/null 2>&1 || true
  fi

  if "$PREFIX/bin/node" -e "const n=require('net'),s=n.connect(${SSH_PORT},'127.0.0.1',()=>{s.destroy();process.exit(0)});s.on('error',()=>process.exit(1));" >/dev/null 2>&1; then
    return 0
  fi

  rm -f "$PREFIX/var/run/sshd.pid" 2>/dev/null || true
  pkill -f "sshd.*${SSH_PORT}" 2>/dev/null || true
  "$PREFIX/bin/sshd" -p "$SSH_PORT" -E "$LOG_DIR/ssh.log" 2>/dev/null || "$PREFIX/bin/sshd" -p "$SSH_PORT" 2>/dev/null || true
}

STOP_REQUESTED=0
NODE_PID=""

cleanup_and_exit() {
  STOP_REQUESTED=1
  if [ -n "$NODE_PID" ] && kill -0 "$NODE_PID" 2>/dev/null; then
    kill -TERM "$NODE_PID" 2>/dev/null || true
    sleep 1
    kill -KILL "$NODE_PID" 2>/dev/null || true
  fi
  rm -f "$NODE_PID_FILE" "$SUP_PID_FILE" 2>/dev/null || true
  pkill -f "sshd.*${SSH_PORT}" 2>/dev/null || true
  pkill -f "cloudflared.*tunnel" 2>/dev/null || true
  exit 0
}

trap cleanup_and_exit TERM INT QUIT

printf '[PROGRESS:95] Menyalakan OpenSSH Server (port %s)...\n' "$SSH_PORT"
configure_and_start_sshd

printf '[PROGRESS:98] Menyalakan Web Dashboard LenzNode (port %s)...\n' "$PANEL_PORT"

cd "$PANEL_DIR" || exit 1

cap_stdout_log() {
  _lfile="$LOG_DIR/panel-stdout.log"
  if [ -f "$_lfile" ]; then
    _sz="$(wc -c < "$_lfile" 2>/dev/null || echo 0)"
    if [ "$_sz" -gt 1048576 ] 2>/dev/null; then
      tail -c 65536 "$_lfile" > "$_lfile.tmp" 2>/dev/null && mv -f "$_lfile.tmp" "$_lfile" 2>/dev/null || true
    fi
  fi
}

while [ "$STOP_REQUESTED" = "0" ]; do
  rm -f "$PANEL_DIR/.restart-requested" 2>/dev/null || true
  cap_stdout_log
  "$PREFIX/bin/node" --max-old-space-size=128 "$PANEL_DIR/server.js" </dev/null >> "$LOG_DIR/panel-stdout.log" 2>&1 &
  NODE_PID=$!
  printf '%s\n' "$NODE_PID" > "$NODE_PID_FILE" 2>/dev/null || true

  set +e
  wait "$NODE_PID"
  EXIT_CODE=$?
  set -e
  NODE_PID=""
  rm -f "$NODE_PID_FILE" 2>/dev/null || true

  if [ "$STOP_REQUESTED" = "1" ]; then
    break
  fi

  if [ "$EXIT_CODE" = "42" ] || [ -f "$PANEL_DIR/.restart-requested" ]; then
    rm -f "$PANEL_DIR/.restart-requested" 2>/dev/null || true
    printf '[INFO] Restart panel LenzNode diminta, memulai ulang...\n'
    sleep 1
    configure_and_start_sshd
    continue
  fi

  printf '[WARN] Panel LenzNode berhenti dengan kode %s; menyalakan ulang dalam 2 detik...\n' "$EXIT_CODE"
  sleep 2
  configure_and_start_sshd
done
