#!/system/bin/sh
# ==============================================================================
# LenzNode Android APK — Native Android Runtime Configuration (Zero PRoot)
# Configures lenz-pkg, shell profile, OpenSSH keys & password, and panel files
# cleanly inside /data/data/com.lenznode.app/{usr,home}.
# ==============================================================================
set -e

emit_progress() {
  printf '[PROGRESS:%s] %s\n' "$1" "$2"
}

log_info() {
  printf '[INFO] %s\n' "$1"
}

log_err() {
  printf '[ERROR] %s\n' "$1" >&2
}

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
FILES_DIR="${FILES_DIR:-$(cd "$SCRIPT_DIR/.." && pwd)}"
RUNTIME_ROOT="${RUNTIME_ROOT:-$(cd "$FILES_DIR/.." && pwd)}"
PREFIX="${PREFIX:-$RUNTIME_ROOT/usr}"
HOME="${HOME:-$RUNTIME_ROOT/home}"
TMPDIR="${TMPDIR:-$PREFIX/tmp}"
BUNDLE_DIR="$FILES_DIR/lenznode-bundle"
TARGET_APP_DIR="$HOME/LenzNode"
SSH_PORT="${SSH_PORT:-2222}"
SSH_PASS="${LENZ_SSH_PASS:-admin123}"

export PREFIX HOME TMPDIR
export LD_LIBRARY_PATH="$PREFIX/lib"
export SSL_CERT_FILE="$PREFIX/etc/tls/cert.pem"
export GIT_EXEC_PATH="$PREFIX/libexec/git-core"
export GIT_TEMPLATE_DIR="$PREFIX/share/git-core/templates"
export PATH="$PREFIX/bin:$PREFIX/bin/applets:/system/bin:/system/xbin"

mkdir -p "$HOME/workspace" "$TARGET_APP_DIR/logs" "$TARGET_APP_DIR/panel" "$TARGET_APP_DIR/apps" "$TARGET_APP_DIR/scripts" \
  "$TMPDIR" "$PREFIX/etc/ssh" "$PREFIX/var/run" "$PREFIX/libexec"
chmod 1777 "$TMPDIR" 2>/dev/null || true

if [ ! -x "$PREFIX/bin/bash" ] || [ ! -x "$PREFIX/bin/node" ]; then
  log_err "Runtime native (bash/node) belum lengkap di $PREFIX/bin"
  exit 1
fi

emit_progress 89 "Menginstal pengelola paket native (pkg/apt) & profil shell..."

# Deploy lenz-pkg.js and create pkg/apt/apt-get command shims
if [ -f "$SCRIPT_DIR/lenz-pkg.js" ]; then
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

# Clean native Android shell profile (NO NODE_OPTIONS memory cap for user processes)
cat > "$HOME/.bashrc" << PROFILEOF
# LenzNode Native Android Shell Profile
export PREFIX="/data/data/com.lenznode.app/usr"
[ -d "$PREFIX" ] || PREFIX="${PREFIX}"
export HOME="/data/data/com.lenznode.app/home"
[ -d "$HOME" ] || HOME="${HOME}"
export TMPDIR="\$PREFIX/tmp"
export LD_LIBRARY_PATH="\$PREFIX/lib"
export SSL_CERT_FILE="\$PREFIX/etc/tls/cert.pem"
export GIT_EXEC_PATH="\$PREFIX/libexec/git-core"
export GIT_TEMPLATE_DIR="\$PREFIX/share/git-core/templates"
export PATH="\$PREFIX/bin:\$PREFIX/bin/applets:/system/bin:/system/xbin:\$PATH"
export LANG=C.UTF-8
export TERM=xterm-256color
export INITIAL_PASSWORD="\${INITIAL_PASSWORD:-123456}"
export PS1='\[\e[1;36m\]lenznode\[\e[0m\]:\[\e[1;34m\]\w\[\e[0m\]\$ '
alias ll='ls -la'
if [ -f "\$HOME/LenzNode/panel/server.js" ]; then
  alias lenz-dir='cd "\$HOME/LenzNode"'
fi
mkdir -p "\$HOME/workspace" 2>/dev/null || true
if [ "\$PWD" = "\$HOME" ] && [ -d "\$HOME/workspace" ]; then
  cd "\$HOME/workspace"
fi
PROFILEOF
cp -f "$HOME/.bashrc" "$HOME/.profile" 2>/dev/null || true

emit_progress 91 "Mengonfigurasi OpenSSH Server (port $SSH_PORT)..."

chmod 700 "$PREFIX/etc/ssh" 2>/dev/null || true
if [ ! -s "$PREFIX/etc/ssh/ssh_host_rsa_key" ] || [ ! -s "$PREFIX/etc/ssh/ssh_host_ed25519_key" ]; then
  "$PREFIX/bin/ssh-keygen" -A >/dev/null 2>&1 || true
fi
chmod 600 "$PREFIX/etc/ssh"/ssh_host_*_key 2>/dev/null || true
chmod 644 "$PREFIX/etc/ssh"/ssh_host_*_key.pub 2>/dev/null || true

cat > "$PREFIX/etc/ssh/sshd_config" << SSHEOF
Port ${SSH_PORT}
ListenAddress 0.0.0.0
PasswordAuthentication yes
PubkeyAuthentication yes
PermitEmptyPasswords no
PrintMotd yes
PidFile ${PREFIX}/var/run/sshd.pid
Subsystem sftp ${PREFIX}/libexec/sftp-server
SSHEOF
chmod 600 "$PREFIX/etc/ssh/sshd_config" 2>/dev/null || true

if [ -x "$PREFIX/bin/passwd" ]; then
  printf '%s\n%s\n' "$SSH_PASS" "$SSH_PASS" | "$PREFIX/bin/passwd" >/dev/null 2>&1 || true
fi

emit_progress 94 "Menyiapkan berkas Web Dashboard LenzNode..."

SHOULD_COPY_BUNDLE=1
if [ "$FORCE_REINSTALL" != "1" ] && [ -f "$TARGET_APP_DIR/panel/server.js" ] && [ -f "$TARGET_APP_DIR/version.json" ] && [ -f "$BUNDLE_DIR/version.json" ]; then
  SHOULD_COPY_BUNDLE="$("$PREFIX/bin/node" -e '
    const fs = require("fs");
    const cmp = (a, b) => {
      const pa = String(a||"0").replace(/^v/,"").split(".").map(n=>parseInt(n,10)||0);
      const pb = String(b||"0").replace(/^v/,"").split(".").map(n=>parseInt(n,10)||0);
      for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
        if ((pa[i]||0) > (pb[i]||0)) return 1;
        if ((pa[i]||0) < (pb[i]||0)) return -1;
      }
      return 0;
    };
    try {
      const cur = JSON.parse(fs.readFileSync(process.argv[1], "utf8")).version;
      const bnd = JSON.parse(fs.readFileSync(process.argv[2], "utf8")).version;
      process.stdout.write(cmp(bnd, cur) > 0 ? "1" : "0");
    } catch (_) { process.stdout.write("1"); }
  ' "$TARGET_APP_DIR/version.json" "$BUNDLE_DIR/version.json" 2>/dev/null || echo 1)"
fi

if [ "$SHOULD_COPY_BUNDLE" = "0" ]; then
  log_info "Mempertahankan runtime/OTA LenzNode yang sudah lebih baru."
elif [ -d "$BUNDLE_DIR" ]; then
  for cfg in auth-config.json vps-config.json sessions.json state.json shares.json root-config.json; do
    if [ -f "$TARGET_APP_DIR/panel/$cfg" ]; then
      cp -f "$TARGET_APP_DIR/panel/$cfg" "$TMPDIR/.keep-$cfg" 2>/dev/null || true
    fi
  done

  [ -d "$BUNDLE_DIR/panel" ] && cp -rf "$BUNDLE_DIR/panel/." "$TARGET_APP_DIR/panel/"
  [ -d "$BUNDLE_DIR/apps" ] && cp -rf "$BUNDLE_DIR/apps/." "$TARGET_APP_DIR/apps/"
  [ -d "$BUNDLE_DIR/scripts" ] && cp -rf "$BUNDLE_DIR/scripts/." "$TARGET_APP_DIR/scripts/"
  [ -f "$BUNDLE_DIR/version.json" ] && cp -f "$BUNDLE_DIR/version.json" "$TARGET_APP_DIR/version.json"
  [ -f "$BUNDLE_DIR/CHANGELOG.md" ] && cp -f "$BUNDLE_DIR/CHANGELOG.md" "$TARGET_APP_DIR/CHANGELOG.md"

  for cfg in auth-config.json vps-config.json sessions.json state.json shares.json root-config.json; do
    if [ -f "$TMPDIR/.keep-$cfg" ]; then
      mv -f "$TMPDIR/.keep-$cfg" "$TARGET_APP_DIR/panel/$cfg" 2>/dev/null || true
    fi
  done

  chmod +x "$TARGET_APP_DIR/scripts/"*.sh "$TARGET_APP_DIR/apps/"*/*.sh 2>/dev/null || true
fi

if [ ! -f "$TARGET_APP_DIR/panel/server.js" ]; then
  log_err "panel/server.js tidak ditemukan di $TARGET_APP_DIR/panel"
  exit 1
fi

date '+%Y-%m-%dT%H:%M:%S' > "$HOME/.lenznode-ready" 2>/dev/null || touch "$HOME/.lenznode-ready"
emit_progress 100 "LenzNode native Android siap dijalankan!"
