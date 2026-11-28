#!/usr/bin/env node
/**
 * lenz-pkg — Native Android Termux-compatible Package Manager for LenzNode
 * Menggunakan pure Node.js built-ins + tar bawaan ($PREFIX/bin/tar) tanpa root/PRoot.
 * Relokasi in-place 27 byte: /data/data/com.termux/files -> /data/data/com.lenznode.app
 */
'use strict';

const fs = require('fs');
const path = require('path');
const os = require('os');
const http = require('http');
const https = require('https');
const zlib = require('zlib');
const crypto = require('crypto');
const { execFileSync } = require('child_process');

const PREFIX = process.env.PREFIX || '/data/data/com.lenznode.app/usr';
const TMP_BASE = process.env.TMPDIR || path.join(PREFIX, 'tmp');
const DPKG_STATUS = path.join(PREFIX, 'var', 'lib', 'dpkg', 'status');
const DPKG_INFO_DIR = path.join(PREFIX, 'var', 'lib', 'dpkg', 'info');
const INDEX_DIR = path.join(PREFIX, 'var', 'lib', 'lenz-pkg');
const INDEX_FILE = path.join(INDEX_DIR, 'Packages');
const CACHE_DEB_DIR = path.join(PREFIX, 'var', 'cache', 'lenz-pkg');
const REPO_URL = 'https://packages.termux.dev/apt/termux-main';

const OLD_PREFIX = '/data/data/com.termux/files';
const NEW_PREFIX = '/data/data/com.lenznode.app';
const OLD_BUF = Buffer.from(OLD_PREFIX, 'ascii');
const NEW_BUF = Buffer.from(NEW_PREFIX, 'ascii');

const PKG_ALIASES = {
  python3: 'python',
  'python3-pip': 'python-pip',
  nodejs: 'nodejs-lts',
  'openssh-server': 'openssh',
  'php-cli': 'php',
  'xz-utils': 'xz',
  sqlite3: 'sqlite',
};

function detectTermuxArch() {
  const m = os.arch();
  if (m === 'arm64') return 'aarch64';
  if (m === 'arm') return 'arm';
  if (m === 'x64') return 'x86_64';
  if (m === 'ia32') return 'i686';
  return 'aarch64';
}

function relocateString(str) {
  return str.includes(OLD_PREFIX) ? str.split(OLD_PREFIX).join(NEW_PREFIX) : str;
}

function relocateBuffer(buf) {
  let idx = buf.indexOf(OLD_BUF);
  if (idx === -1) return buf;
  while (idx !== -1) {
    NEW_BUF.copy(buf, idx);
    idx = buf.indexOf(OLD_BUF, idx + OLD_BUF.length);
  }
  return buf;
}

function downloadToBuffer(urlStr, redirects = 0) {
  return new Promise((resolve, reject) => {
    if (redirects > 6) return reject(new Error('Terlalu banyak redirect HTTP'));
    const lib = urlStr.startsWith('https:') ? https : http;
    const req = lib.get(
      urlStr,
      { headers: { 'User-Agent': 'LenzNode-lenz-pkg/2.3.0' }, timeout: 45000 },
      (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
          res.resume();
          const next = new URL(res.headers.location, urlStr).toString();
          return resolve(downloadToBuffer(next, redirects + 1));
        }
        if (res.statusCode !== 200) {
          res.resume();
          return reject(new Error(`HTTP ${res.statusCode} untuk ${urlStr}`));
        }
        const chunks = [];
        res.on('data', (d) => chunks.push(d));
        res.on('end', () => resolve(Buffer.concat(chunks)));
      }
    );
    req.on('timeout', () => req.destroy(new Error(`Timeout saat mengunduh ${urlStr}`)));
    req.on('error', reject);
  });
}

async function downloadToFile(urlStr, destPath, redirects = 0) {
  const buf = await downloadToBuffer(urlStr, redirects);
  fs.mkdirSync(path.dirname(destPath), { recursive: true });
  const tmpPath = destPath + '.part';
  fs.writeFileSync(tmpPath, buf);
  fs.renameSync(tmpPath, destPath);
  return buf.length;
}

function parseDpkgStatus() {
  const installed = new Map();
  const provides = new Set();
  if (!fs.existsSync(DPKG_STATUS)) return { installed, provides };
  const raw = fs.readFileSync(DPKG_STATUS, 'utf8');
  const stanzas = raw.split(/\r?\n\r?\n/);
  for (const s of stanzas) {
    if (!s.trim()) continue;
    let name = '';
    let version = '';
    let isOk = false;
    let prov = [];
    for (const line of s.split(/\r?\n/)) {
      if (line.startsWith('Package:')) name = line.slice(8).trim();
      else if (line.startsWith('Version:')) version = line.slice(8).trim();
      else if (line.startsWith('Status:')) isOk = line.includes('installed');
      else if (line.startsWith('Provides:')) {
        prov = line
          .slice(9)
          .split(',')
          .map((x) => x.replace(/\(.*?\)/g, '').split(':')[0].trim())
          .filter(Boolean);
      }
    }
    if (name && isOk) {
      installed.set(name, { name, version, stanza: s.trim() });
      for (const p of prov) provides.add(p);
    }
  }
  return { installed, provides };
}

function writeDpkgStatusStanzas(map) {
  fs.mkdirSync(path.dirname(DPKG_STATUS), { recursive: true });
  const content = Array.from(map.values())
    .map((entry) => entry.stanza.trim())
    .join('\n\n') + '\n';
  fs.writeFileSync(DPKG_STATUS, content, 'utf8');
}

function parsePackagesIndex(rawText) {
  const index = new Map();
  const stanzas = rawText.split(/\r?\n\r?\n/);
  for (const s of stanzas) {
    if (!s.trim()) continue;
    let name = '';
    let version = '';
    let arch = '';
    let dependsRaw = '';
    let providesRaw = '';
    let filename = '';
    let size = 0;
    let sha256 = '';
    let desc = '';
    for (const rawLine of s.split(/\r?\n/)) {
      const line = relocateString(rawLine);
      if (/^\s/.test(line)) continue;
      const c = line.indexOf(':');
      if (c <= 0) continue;
      const k = line.slice(0, c);
      const v = line.slice(c + 1).trim();
      if (k === 'Package') name = v;
      else if (k === 'Version') version = v;
      else if (k === 'Architecture') arch = v;
      else if (k === 'Depends') dependsRaw = v;
      else if (k === 'Provides') providesRaw = v;
      else if (k === 'Filename') filename = v;
      else if (k === 'Size') size = parseInt(v, 10) || 0;
      else if (k === 'SHA256') sha256 = v;
      else if (k === 'Description') desc = v;
    }
    if (name && filename) {
      index.set(name, {
        name,
        version,
        architecture: arch,
        depends: dependsRaw
          ? dependsRaw.split(',').map((x) => x.trim()).filter(Boolean)
          : [],
        provides: providesRaw
          ? providesRaw.split(',').map((x) => x.replace(/\(.*?\)/g, '').split(':')[0].trim()).filter(Boolean)
          : [],
        filename,
        size,
        sha256,
        description: desc,
      });
    }
  }
  return index;
}

async function ensureIndex(force = false) {
  fs.mkdirSync(INDEX_DIR, { recursive: true });
  let stale = true;
  if (!force && fs.existsSync(INDEX_FILE)) {
    const ageMs = Date.now() - fs.statSync(INDEX_FILE).mtimeMs;
    if (ageMs < 6 * 3600 * 1000) stale = false;
  }
  if (stale) {
    const arch = detectTermuxArch();
    const url = `${REPO_URL}/dists/stable/main/binary-${arch}/Packages.gz`;
    process.stdout.write(`Mengunduh indeks paket (${arch})...\n`);
    const gz = await downloadToBuffer(url);
    const plain = zlib.gunzipSync(gz);
    fs.writeFileSync(INDEX_FILE, plain);
  }
  return parsePackagesIndex(fs.readFileSync(INDEX_FILE, 'utf8'));
}

function stripDep(token) {
  return token.replace(/\(.*?\)/g, '').split(':')[0].trim();
}

function resolveDependencies(targets, index, installed, installedProvides, upgradeSet = new Set()) {
  const providesLookup = new Map();
  for (const pkg of index.values()) {
    for (const p of pkg.provides) {
      if (!providesLookup.has(p)) providesLookup.set(p, pkg);
    }
  }
  const ordered = [];
  const visiting = new Set();
  const visited = new Set();

  function isSatisfied(name) {
    if (upgradeSet.has(name) && !visited.has(name)) return false;
    return visited.has(name) || installed.has(name) || installedProvides.has(name);
  }

  function visit(rawName) {
    const name = PKG_ALIASES[rawName] || rawName;
    if (visited.has(name) || visiting.has(name)) return;
    if (!upgradeSet.has(name) && (installed.has(name) || installedProvides.has(name))) return;
    const pkg = index.get(name) || providesLookup.get(name);
    if (!pkg) return;
    if (visited.has(pkg.name) || visiting.has(pkg.name)) return;
    if (!upgradeSet.has(pkg.name) && installed.has(pkg.name)) return;

    visiting.add(pkg.name);
    for (const group of pkg.depends) {
      const alts = group.split('|').map(stripDep).filter(Boolean);
      if (alts.some(isSatisfied)) continue;
      const chosen = alts.find((a) => index.has(a) || providesLookup.has(a));
      if (chosen) visit(chosen);
    }
    visiting.delete(pkg.name);
    visited.add(pkg.name);
    ordered.push(pkg);
  }

  for (const t of targets) {
    const mapped = PKG_ALIASES[t] || t;
    if (!index.has(mapped) && !providesLookup.has(mapped)) {
      throw new Error(`Paket '${t}' tidak ditemukan di repositori. Jalankan 'pkg update' atau cek nama paket.`);
    }
    visit(mapped);
  }
  return ordered;
}

function extractArDataTar(debPath, outDir) {
  const buf = fs.readFileSync(debPath);
  if (buf.subarray(0, 8).toString('ascii') !== '!<arch>\n') {
    throw new Error(`Format .deb tidak valid: ${debPath}`);
  }
  let pos = 8;
  while (pos + 60 <= buf.length) {
    const rawName = buf.subarray(pos, pos + 16).toString('ascii').trim().replace(/\/$/, '');
    const size = parseInt(buf.subarray(pos + 48, pos + 58).toString('ascii').trim(), 10);
    pos += 60;
    if (!Number.isFinite(size) || size < 0) break;
    if (rawName.startsWith('data.tar')) {
      const outPath = path.join(outDir, rawName);
      fs.writeFileSync(outPath, buf.subarray(pos, pos + size));
      return { memberName: rawName, filePath: outPath };
    }
    pos += size + (size % 2);
  }
  throw new Error(`Member data.tar tidak ditemukan di ${debPath}`);
}

function copyRelocatedTree(srcDir, destDir, recorded, relBase = '') {
  fs.mkdirSync(destDir, { recursive: true });
  const entries = fs.readdirSync(srcDir);
  for (const name of entries) {
    const src = path.join(srcDir, name);
    const dest = path.join(destDir, name);
    const rel = relBase ? `${relBase}/${name}` : name;
    const st = fs.lstatSync(src);
    if (st.isSymbolicLink()) {
      const rawTarget = fs.readlinkSync(src);
      const newTarget = relocateString(rawTarget);
      try { fs.unlinkSync(dest); } catch (_) {}
      fs.symlinkSync(newTarget, dest);
      recorded.push(`${NEW_PREFIX}/usr/${rel}`);
    } else if (st.isDirectory()) {
      copyRelocatedTree(src, dest, recorded, rel);
    } else {
      fs.mkdirSync(path.dirname(dest), { recursive: true });
      try { fs.unlinkSync(dest); } catch (_) {}
      const data = relocateBuffer(fs.readFileSync(src));
      fs.writeFileSync(dest, data);
      const isExec =
        (st.mode & 0o111) !== 0 ||
        rel.startsWith('bin/') ||
        rel.startsWith('libexec/') ||
        rel.startsWith('sbin/') ||
        rel.includes('.so') ||
        (data.length >= 4 && data[0] === 0x7f && data[1] === 0x45 && data[2] === 0x4c && data[3] === 0x46) ||
        (data.length >= 2 && data[0] === 0x23 && data[1] === 0x21);
      try { fs.chmodSync(dest, isExec ? 0o755 : 0o644); } catch (_) {}
      recorded.push(`${NEW_PREFIX}/usr/${rel}`);
    }
  }
}

async function installPkgList(targets, upgradeSet = new Set()) {
  const index = await ensureIndex(false);
  const { installed, provides } = parseDpkgStatus();
  const plan = resolveDependencies(targets, index, installed, provides, upgradeSet);

  if (plan.length === 0) {
    console.log('Semua paket yang diminta sudah versi terbaru.');
    return;
  }

  console.log(`Akan memasang ${plan.length} paket: ${plan.map((p) => p.name).join(', ')}`);
  fs.mkdirSync(CACHE_DEB_DIR, { recursive: true });
  fs.mkdirSync(DPKG_INFO_DIR, { recursive: true });
  fs.mkdirSync(TMP_BASE, { recursive: true });

  const tarBin = path.join(PREFIX, 'bin', 'tar');
  const stageRoot = path.join(TMP_BASE, `lenzpkg-${process.pid}`);

  try {
    for (let i = 0; i < plan.length; i++) {
      const pkg = plan[i];
      console.log(`[${i + 1}/${plan.length}] Mengunduh ${pkg.name} (${pkg.version})...`);
      const debPath = path.join(CACHE_DEB_DIR, `${pkg.name}_${pkg.architecture}.deb`);
      await downloadToFile(`${REPO_URL}/${pkg.filename}`, debPath);

      if (pkg.sha256) {
        const hash = crypto.createHash('sha256').update(fs.readFileSync(debPath)).digest('hex');
        if (hash.toLowerCase() !== pkg.sha256.toLowerCase()) {
          fs.unlinkSync(debPath);
          throw new Error(`Checksum SHA256 gagal untuk ${pkg.name}`);
        }
      }

      fs.rmSync(stageRoot, { recursive: true, force: true });
      fs.mkdirSync(stageRoot, { recursive: true });
      const { memberName, filePath: tarFile } = extractArDataTar(debPath, stageRoot);
      const extractDir = path.join(stageRoot, 'extract');
      fs.mkdirSync(extractDir, { recursive: true });

      const tarArgs = [];
      if (memberName.endsWith('.xz')) tarArgs.push('-xJf');
      else if (memberName.endsWith('.gz')) tarArgs.push('-xzf');
      else if (memberName.endsWith('.zst')) tarArgs.push('--zstd', '-xf');
      else tarArgs.push('-xf');
      tarArgs.push(tarFile, '-C', extractDir, '--no-same-owner');

      execFileSync(tarBin, tarArgs, {
        env: Object.assign({}, process.env, {
          LD_LIBRARY_PATH: path.join(PREFIX, 'lib'),
          PATH: `${path.join(PREFIX, 'bin')}:/system/bin:/system/xbin`,
        }),
        stdio: 'inherit',
      });

      const recorded = [];
      const extractedUsr = path.join(extractDir, 'data', 'data', 'com.termux', 'files', 'usr');
      if (fs.existsSync(extractedUsr)) {
        console.log(`[${i + 1}/${plan.length}] Memasang ${pkg.name}...`);
        copyRelocatedTree(extractedUsr, PREFIX, recorded);
      }

      fs.writeFileSync(path.join(DPKG_INFO_DIR, `${pkg.name}.list`), recorded.join('\n') + '\n', 'utf8');
      const lines = [
        `Package: ${pkg.name}`,
        'Status: install ok installed',
        pkg.architecture ? `Architecture: ${pkg.architecture}` : '',
        `Version: ${pkg.version}`,
        pkg.provides.length ? `Provides: ${pkg.provides.join(', ')}` : '',
        pkg.depends.length ? `Depends: ${pkg.depends.join(', ')}` : '',
        `Description: ${pkg.description || 'Installed via lenz-pkg'}`,
      ].filter(Boolean);
      installed.set(pkg.name, { name: pkg.name, version: pkg.version, stanza: lines.join('\n') });
      writeDpkgStatusStanzas(installed);
      try { fs.unlinkSync(debPath); } catch (_) {}
    }
  } finally {
    fs.rmSync(stageRoot, { recursive: true, force: true });
  }
  console.log('Selesai! Paket berhasil dipasang secara native Android.');
}

function removePkgList(targets) {
  const { installed } = parseDpkgStatus();
  let removed = 0;
  for (const rawName of targets) {
    const name = PKG_ALIASES[rawName] || rawName;
    if (!installed.has(name)) {
      console.log(`Paket '${name}' belum terpasang.`);
      continue;
    }
    const listFile = path.join(DPKG_INFO_DIR, `${name}.list`);
    if (fs.existsSync(listFile)) {
      const files = fs.readFileSync(listFile, 'utf8').split(/\r?\n/).filter(Boolean).reverse();
      for (const f of files) {
        try {
          const st = fs.lstatSync(f);
          if (!st.isDirectory()) fs.unlinkSync(f);
        } catch (_) {}
      }
      try { fs.unlinkSync(listFile); } catch (_) {}
    }
    installed.delete(name);
    removed++;
    console.log(`Paket '${name}' dihapus.`);
  }
  if (removed > 0) writeDpkgStatusStanzas(installed);
}

function printHelp() {
  console.log(`lenz-pkg — Pengelola Paket Native Android untuk LenzNode

Penggunaan:
  pkg update                   Perbarui daftar paket dari repositori Termux
  pkg upgrade                  Perbarui semua paket yang memiliki versi baru
  pkg install <paket...>       Pasang paket baru (mis. python, php, ffmpeg, vim)
  pkg remove <paket...>        Hapus paket terpasang
  pkg search <kata-kunci>      Cari paket yang tersedia
  pkg show <paket>             Tampilkan detail paket
  pkg list-installed           Lihat daftar paket terpasang
`);
}

async function main() {
  const args = process.argv.slice(2).filter((a) => a !== '-y' && a !== '--yes' && a !== '-q' && a !== '--quiet' && a !== '--no-install-recommends');
  const cmd = (args[0] || '').toLowerCase();
  const rest = args.slice(1).filter((a) => !a.startsWith('-'));

  if (!cmd || cmd === 'help' || cmd === '--help' || cmd === '-h') {
    printHelp();
    return;
  }
  if (cmd === 'update') {
    const idx = await ensureIndex(true);
    console.log(`Daftar paket diperbarui (${idx.size} paket tersedia).`);
    return;
  }
  if (cmd === 'install' || cmd === 'add' || cmd === 'i') {
    if (rest.length === 0) {
      console.error('Sebutkan nama paket, contoh: pkg install python');
      process.exit(1);
    }
    await installPkgList(rest);
    return;
  }
  if (cmd === 'upgrade' || cmd === 'full-upgrade' || cmd === 'dist-upgrade') {
    const idx = await ensureIndex(true);
    const { installed } = parseDpkgStatus();
    const outdated = [];
    for (const [name, cur] of installed.entries()) {
      const latest = idx.get(name);
      if (latest && latest.version && cur.version && latest.version !== cur.version) {
        outdated.push(name);
      }
    }
    if (outdated.length === 0) {
      console.log('Semua paket sudah versi terbaru.');
      return;
    }
    await installPkgList(outdated, new Set(outdated));
    return;
  }
  if (cmd === 'remove' || cmd === 'uninstall' || cmd === 'purge' || cmd === 'del') {
    if (rest.length === 0) {
      console.error('Sebutkan nama paket yang ingin dihapus.');
      process.exit(1);
    }
    removePkgList(rest);
    return;
  }
  if (cmd === 'search') {
    const q = (rest[0] || '').toLowerCase();
    if (!q) {
      console.error('Masukkan kata kunci pencarian, contoh: pkg search python');
      process.exit(1);
    }
    const idx = await ensureIndex(false);
    let shown = 0;
    for (const pkg of idx.values()) {
      if (pkg.name.toLowerCase().includes(q) || (pkg.description || '').toLowerCase().includes(q)) {
        console.log(`${pkg.name}/${pkg.architecture} ${pkg.version} - ${pkg.description}`);
        if (++shown >= 40) break;
      }
    }
    if (shown === 0) console.log('Tidak ada paket yang cocok.');
    return;
  }
  if (cmd === 'show' || cmd === 'info') {
    const name = PKG_ALIASES[rest[0]] || rest[0];
    if (!name) {
      console.error('Sebutkan nama paket, contoh: pkg show python');
      process.exit(1);
    }
    const idx = await ensureIndex(false);
    const pkg = idx.get(name);
    if (!pkg) {
      console.error(`Paket '${name}' tidak ditemukan.`);
      process.exit(1);
    }
    console.log(`Package: ${pkg.name}`);
    console.log(`Version: ${pkg.version}`);
    console.log(`Architecture: ${pkg.architecture}`);
    console.log(`Size: ${Math.round(pkg.size / 1024)} KB`);
    if (pkg.depends.length) console.log(`Depends: ${pkg.depends.join(', ')}`);
    console.log(`Description: ${pkg.description}`);
    return;
  }
  if (cmd === 'list-installed' || cmd === 'list') {
    const { installed } = parseDpkgStatus();
    for (const [name, info] of installed.entries()) {
      console.log(`${name} (${info.version})`);
    }
    return;
  }
  console.error(`Perintah tidak dikenal: ${cmd}`);
  printHelp();
  process.exit(1);
}

main().catch((err) => {
  console.error(`[ERROR] ${err.message}`);
  process.exit(1);
});
