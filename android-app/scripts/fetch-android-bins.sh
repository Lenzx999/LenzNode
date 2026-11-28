#!/usr/bin/env bash
# ==============================================================================
# LenzNode Android APK — Encrypted Runtime Bundle Packer (100% Native Android)
# Obfuscates panel/server.js & panel/public HTML scripts, removes any stale PRoot
# jniLibs binaries, and packs runtime into XOR-masked assets/lenznode-bundle.dat.
# ==============================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_APP_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$ANDROID_APP_DIR/.." && pwd)"

JNILIBS_DIR="$ANDROID_APP_DIR/app/src/main/jniLibs"
ASSETS_DIR="$ANDROID_APP_DIR/app/src/main/assets"
PLAIN_BUNDLE_DIR="$ASSETS_DIR/lenznode-bundle"
ENCRYPTED_BUNDLE_FILE="$ASSETS_DIR/lenznode-bundle.dat"
WORK_DIR="$(mktemp -d 2>/dev/null || mktemp -d -t lenz-bins)"
trap 'rm -rf "$WORK_DIR"' EXIT

log() { printf '[pack-bundle] %s\n' "$*"; }
err() { printf '[pack-bundle][ERROR] %s\n' "$*" >&2; exit 1; }

to_native_path() {
  if command -v cygpath >/dev/null 2>&1; then
    cygpath -w "$1"
  else
    printf '%s' "$1"
  fi
}

pack_encrypted_bundle() {
  command -v node >/dev/null 2>&1 || err "Node.js is required to pack assets/lenznode-bundle.dat"

  local stage_dir="$WORK_DIR/bundle-stage"
  rm -rf "$stage_dir"
  mkdir -p "$stage_dir/panel" "$stage_dir/apps" "$stage_dir/scripts"

  [ -d "$REPO_ROOT/panel" ] && cp -rf "$REPO_ROOT/panel/." "$stage_dir/panel/"
  [ -d "$REPO_ROOT/apps" ] && cp -rf "$REPO_ROOT/apps/." "$stage_dir/apps/"
  [ -d "$REPO_ROOT/scripts" ] && cp -rf "$REPO_ROOT/scripts/." "$stage_dir/scripts/"
  [ -f "$REPO_ROOT/version.json" ] && cp -f "$REPO_ROOT/version.json" "$stage_dir/version.json"
  [ -f "$REPO_ROOT/CHANGELOG.md" ] && cp -f "$REPO_ROOT/CHANGELOG.md" "$stage_dir/CHANGELOG.md"

  # Strip runtime secrets / user configs before packaging into APK
  rm -rf "$stage_dir/panel/node_modules" "$stage_dir/apps/9router/node_modules"
  rm -f \
    "$stage_dir/panel/auth-config.json" \
    "$stage_dir/panel/vps-config.json" \
    "$stage_dir/panel/sessions.json" \
    "$stage_dir/panel/state.json" \
    "$stage_dir/panel/shares.json" \
    "$stage_dir/panel/root-config.json"

  local obf_dir=""
  for cand in "$REPO_ROOT/scripts/node_modules/javascript-obfuscator" "$ANDROID_APP_DIR/node_modules/javascript-obfuscator"; do
    if [ -d "$cand" ]; then
      obf_dir="$cand"
      break
    fi
  done

  if [ -z "$obf_dir" ] && command -v npm >/dev/null 2>&1; then
    log "Installing javascript-obfuscator in temporary build staging..."
    npm --prefix "$WORK_DIR/obf-tools" install --no-save --no-audit --no-fund javascript-obfuscator >/dev/null 2>&1 || true
    if [ -d "$WORK_DIR/obf-tools/node_modules/javascript-obfuscator" ]; then
      obf_dir="$WORK_DIR/obf-tools/node_modules/javascript-obfuscator"
    fi
  fi

  local packer_js="$WORK_DIR/pack_bundle.js"
  cat > "$packer_js" << 'JSEOF'
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

const stageDir = process.argv[2];
const outDat = process.argv[3];
const obfDir = process.argv[4];

let JavaScriptObfuscator = null;
if (obfDir && fs.existsSync(obfDir)) {
  try { JavaScriptObfuscator = require(obfDir); } catch (_) {}
}

if (JavaScriptObfuscator) {
  const nodeOpts = {
    compact: true,
    controlFlowFlattening: true,
    controlFlowFlatteningThreshold: 0.55,
    deadCodeInjection: true,
    deadCodeInjectionThreshold: 0.2,
    debugProtection: false,
    disableConsoleOutput: false,
    identifierNamesGenerator: 'hexadecimal',
    renameGlobals: false,
    rotateStringArray: true,
    selfDefending: false,
    stringArray: true,
    stringArrayEncoding: ['base64'],
    stringArrayThreshold: 0.75,
    target: 'node',
  };
  const browserOpts = {
    compact: true,
    controlFlowFlattening: false,
    deadCodeInjection: false,
    debugProtection: false,
    disableConsoleOutput: false,
    identifierNamesGenerator: 'hexadecimal',
    renameGlobals: false,
    rotateStringArray: true,
    selfDefending: false,
    stringArray: true,
    stringArrayEncoding: ['base64'],
    stringArrayThreshold: 0.75,
    target: 'browser',
  };

  const serverJs = path.join(stageDir, 'panel', 'server.js');
  if (fs.existsSync(serverJs)) {
    const raw = fs.readFileSync(serverJs, 'utf8');
    const obf = JavaScriptObfuscator.obfuscate(raw, nodeOpts);
    fs.writeFileSync(serverJs, obf.getObfuscatedCode(), 'utf8');
    console.log('[pack-bundle] Obfuscated panel/server.js');
  }

  for (const htmlName of ['index.html', 'login.html']) {
    const htmlPath = path.join(stageDir, 'panel', 'public', htmlName);
    if (!fs.existsSync(htmlPath)) continue;
    let html = fs.readFileSync(htmlPath, 'utf8');
    html = html.replace(/<script\b(?![^>]*\bsrc\b)[^>]*>([\s\S]*?)<\/script>/gi, (m, body) => {
      if (!body || body.trim().length < 300) return m;
      try {
        return `<script>\n${JavaScriptObfuscator.obfuscate(body, browserOpts).getObfuscatedCode()}\n</script>`;
      } catch (_) {
        return m;
      }
    });
    fs.writeFileSync(htmlPath, html, 'utf8');
    console.log(`[pack-bundle] Obfuscated inline scripts in ${htmlName}`);
  }
} else {
  console.log('[pack-bundle] javascript-obfuscator unavailable, packing clean bundle');
}

// Normalize LF line endings
(function norm(dir) {
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, ent.name);
    if (ent.isDirectory()) norm(full);
    else if (/\.(sh|js|json|html|css|md|yml|yaml)$/.test(ent.name)) {
      try {
        const s = fs.readFileSync(full, 'utf8');
        if (s.includes('\r\n')) fs.writeFileSync(full, s.replace(/\r\n/g, '\n'), 'utf8');
      } catch (_) {}
    }
  }
})(stageDir);

const crcTable = new Uint32Array(256);
for (let n = 0; n < 256; n++) {
  let c = n;
  for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
  crcTable[n] = c >>> 0;
}
function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = crcTable[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

const files = [];
(function walk(dir, rel) {
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, ent.name);
    const r = rel ? `${rel}/${ent.name}` : ent.name;
    if (ent.isDirectory()) walk(full, r);
    else if (ent.isFile()) files.push({ full, rel: r });
  }
})(stageDir, '');

const localParts = [];
const centralParts = [];
let offset = 0;
for (const f of files) {
  const data = fs.readFileSync(f.full);
  const nameBuf = Buffer.from(f.rel, 'utf8');
  const crc = crc32(data);
  const lfh = Buffer.alloc(30);
  lfh.writeUInt32LE(0x04034b50, 0);
  lfh.writeUInt16LE(20, 4);
  lfh.writeUInt16LE(0, 6);
  lfh.writeUInt16LE(0, 8);
  lfh.writeUInt32LE(crc, 14);
  lfh.writeUInt32LE(data.length, 18);
  lfh.writeUInt32LE(data.length, 22);
  lfh.writeUInt16LE(nameBuf.length, 26);
  localParts.push(lfh, nameBuf, data);

  const cdh = Buffer.alloc(46);
  cdh.writeUInt32LE(0x02014b50, 0);
  cdh.writeUInt16LE(20, 4);
  cdh.writeUInt16LE(20, 6);
  cdh.writeUInt16LE(0, 8);
  cdh.writeUInt32LE(0, 10);
  cdh.writeUInt32LE(crc, 16);
  cdh.writeUInt32LE(data.length, 20);
  cdh.writeUInt32LE(data.length, 24);
  cdh.writeUInt16LE(nameBuf.length, 28);
  cdh.writeUInt32LE(offset, 42);
  centralParts.push(cdh, nameBuf);

  offset += 30 + nameBuf.length + data.length;
}
const centralBuf = Buffer.concat(centralParts);
const eocd = Buffer.alloc(22);
eocd.writeUInt32LE(0x06054b50, 0);
eocd.writeUInt16LE(files.length, 8);
eocd.writeUInt16LE(files.length, 10);
eocd.writeUInt32LE(centralBuf.length, 12);
eocd.writeUInt32LE(offset, 16);

const zipBuf = Buffer.concat([...localParts, centralBuf, eocd]);
const key = crypto.createHash('sha256').update('com.lenznode.app:LenzNode-APK-Bundle-v1', 'utf8').digest();
const masked = Buffer.allocUnsafe(zipBuf.length);
for (let i = 0; i < zipBuf.length; i++) masked[i] = zipBuf[i] ^ key[i & 31];
fs.writeFileSync(outDat, masked);
console.log(`[pack-bundle] Packed ${files.length} files -> ${outDat} (${masked.length} bytes)`);
JSEOF

  node "$(to_native_path "$packer_js")" \
    "$(to_native_path "$stage_dir")" \
    "$(to_native_path "$ENCRYPTED_BUNDLE_FILE")" \
    "$(to_native_path "$obf_dir")"

  [ -s "$ENCRYPTED_BUNDLE_FILE" ] || err "Failed to generate $ENCRYPTED_BUNDLE_FILE"
  rm -rf "$PLAIN_BUNDLE_DIR"
}

# Remove legacy PRoot/BusyBox native libraries if present
rm -rf "$JNILIBS_DIR"
pack_encrypted_bundle
log "Done."
