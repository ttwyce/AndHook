package com.andhook.app.core.frida

import com.andhook.app.core.CoreException
import com.andhook.app.core.toMap
import com.andhook.app.core.hook.DexParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Frida JS source used for one-shot in-memory DEX scanning (with deep header repair + classloader paths). */
object DexDumpScript {
    const val MAX_DEX_BYTES = 64 * 1024 * 1024
    const val MAX_TOTAL_BYTES = 128 * 1024 * 1024
    const val MAX_FILES = 50
    const val MAX_RANGE_BYTES = 16L * 1024 * 1024 * 1024
    const val SCAN_BUDGET_MS = 40_000L
    const val STANDARD_BUDGET_MS = 22_000L
    const val BANGCLE_SCAN_BUDGET_MS = 48_000L
    const val BANGCLE_STANDARD_BUDGET_MS = 18_000L
    const val CHUNK_BYTES = 16 * 1024 * 1024
    const val JAVA_GATE_MS = 2_000L

    fun build(jobId: String, packer: String = PackerProfiles.AUTO, pkg: String = ""): String {
        val id = JSONObject.quote(jobId)
        val pkgLit = JSONObject.quote(pkg)
        val resolved = PackerProfiles.resolveId(packer, null)
        val bangcle = resolved == PackerProfiles.BANGCLE
        val totalBudget = if (bangcle) BANGCLE_SCAN_BUDGET_MS else SCAN_BUDGET_MS
        val standardBudget = if (bangcle) BANGCLE_STANDARD_BUDGET_MS else STANDARD_BUDGET_MS
        val profileLit = JSONObject.quote(resolved)
        return """
(function () {
  var jobId = $id;
  var PKG = $pkgLit;
  var PROFILE = $profileLit;
  var BANGCLE = $bangcle;
  var MAX_DEX = $MAX_DEX_BYTES;
  var MAX_TOTAL = $MAX_TOTAL_BYTES;
  var MAX_FILES = $MAX_FILES;
  var MAX_RANGE = $MAX_RANGE_BYTES;
  var TOTAL_BUDGET = ${totalBudget};
  var STANDARD_BUDGET = ${standardBudget};
  var CHUNK = $CHUNK_BYTES;
  var JAVA_GATE_MS = $JAVA_GATE_MS;
  var startedAt = Date.now();
  var totalDeadline = startedAt + TOTAL_BUDGET;
  var standardDeadline = startedAt + STANDARD_BUDGET;
  var stats = {
    ranges: 0, scannedBytes: 0, skippedRanges: 0, skippedLargeRanges: 0,
    found: 0, deepCandidates: 0, deepInvalid: 0, repairAttempts: 0,
    sent: 0, sentBytes: 0, pathSent: 0, pathFiles: 0, mappedDexPaths: 0,
    appDataDexFiles: 0, classLoaders: 0, javaReady: false, artReady: false, javaGateTimedOut: false,
    truncated: 0, invalid: 0, errors: 0, timedOut: false,
    profile: PROFILE, corruptMagicHits: 0,
    rejectVersion: 0, rejectHeader: 0, rejectTable: 0, rejectRange: 0
  };
  var seen = {};
  var seenDeep = {};
  var seenPaths = {};
  var sentFiles = 0;
  var sentBytes = 0;

  function badTable(off, count, entry, fileSize) {
    if (count === 0) return false;
    return off < 0x70 || off + count * entry > fileSize;
  }

  function isSkippedFile(path) {
    if (!path) return false;
    var p = String(path).toLowerCase().replace(/\s+\(deleted\)$/, '');
    if (p.indexOf('/system/') === 0 || p.indexOf('/apex/') === 0 || p.indexOf('/vendor/') === 0 ||
        p.indexOf('/product/') === 0 || p.indexOf('/data/dalvik-cache/') === 0 || p.indexOf('/data/misc/') === 0) {
      return true;
    }
    return /\.(so|art|oat|apk|jar|zip|ttf|otf|png|jpe?g|webp|mp4|mp3|db|sqlite)$/.test(p);
  }

  function rangePriority(r) {
    var path = r.file && r.file.path ? String(r.file.path) : '';
    var score = 0;
    if (!path) score += 100;
    else if (/^\/memfd:/.test(path) || path.indexOf('/dev/ashmem') === 0 || path.indexOf('anon:') >= 0) score += 90;
    else if (path.indexOf('/data/data/') === 0 || path.indexOf('/data/user/') === 0 || path.indexOf('/data/app/') === 0) score += 50;
    if (BANGCLE) {
      var lower = String(path).toLowerCase();
      if (/\.(vdex|odex)$/.test(lower)) score += 85;
      else if (path.indexOf('/data/data/') === 0 || path.indexOf('/data/user/') === 0) score += 60;
      if (r.protection === 'rw-') score += 8;
    } else if (r.protection === 'rw-') score += 5;
    return score;
  }

  function reject(code) {
    stats.invalid++;
    var k = 'reject' + code;
    stats[k] = (stats[k] || 0) + 1;
  }

  // Estimates a DEX candidate size from map_list (including data items) or
  // header file_size. Used for damaged headers and deep-search candidates.
  function estimateSize(basePtr, rangeEnd) {
    try {
      var mapOff = basePtr.add(0x34).readU32();
      if (mapOff >= 0x70 && mapOff < MAX_DEX) {
        var mapPtr = basePtr.add(mapOff);
        if (mapPtr.add(4).compare(rangeEnd) <= 0) {
          var mapSize = mapPtr.readU32();
          if (mapSize >= 2 && mapSize <= 2000) {
            var endOff = mapOff + 4 + mapSize * 12;
            if (endOff >= 0x70 && endOff <= MAX_DEX && basePtr.add(endOff).compare(rangeEnd) <= 0) {
              var maxEnd = endOff;
              for (var mi = 0; mi < mapSize; mi++) {
                var itemPtr = mapPtr.add(4 + mi * 12);
                if (itemPtr.add(12).compare(rangeEnd) > 0) break;
                var itemSize = itemPtr.add(4).readU32();
                var itemOff = itemPtr.add(8).readU32();
                if (itemSize <= MAX_DEX && itemOff < MAX_DEX) {
                  var candidate = itemOff + itemSize;
                  if (candidate > maxEnd && candidate <= MAX_DEX && basePtr.add(candidate).compare(rangeEnd) <= 0) {
                    maxEnd = candidate;
                  }
                }
              }
              if (maxEnd >= 0x70) return maxEnd;
            }
          }
        }
      }
    } catch (eMap) {}
    try {
      var fileSize = basePtr.add(0x20).readU32();
      if (fileSize >= 0x70 && fileSize <= MAX_DEX && basePtr.add(fileSize).compare(rangeEnd) <= 0) return fileSize;
    } catch (eSize) {}
    return 0;
  }

  function sendCandidate(basePtr, realSize, deep, source) {
    if (realSize < 0x70) return 0;
    if (realSize > MAX_DEX) { stats.truncated++; return 0; }
    var key = basePtr.toString() + ':' + realSize;
    if (seen[key] || seenDeep[key]) return 0;
    if (deep) seenDeep[key] = true; else seen[key] = true;
    if (sentFiles >= MAX_FILES || sentBytes + realSize > MAX_TOTAL) { stats.truncated++; return 0; }
    var bytes = null;
    try { bytes = Memory.readByteArray(basePtr, realSize); } catch (eRead) { stats.errors++; return 0; }
    if (!bytes) { stats.errors++; return 0; }
    send({ type: 'ah_dex_dump', jobId: jobId, address: basePtr.toString(), size: realSize, deep: deep, source: source }, bytes);
    sentFiles++;
    sentBytes += realSize;
    stats.sent = sentFiles;
    stats.sentBytes = sentBytes;
    return 1;
  }

  function retryWithRepair(hitPtr, rangeEnd, reason) {
    stats['reject' + reason] = (stats['reject' + reason] || 0) + 1;
    if (!BANGCLE) { stats.invalid++; return; }
    var realSize = estimateSize(hitPtr, rangeEnd);
    if (realSize <= 0) { stats.invalid++; return; }
    var key = hitPtr.toString() + ':' + realSize;
    if (seen[key] || seenDeep[key]) { stats.invalid++; return; }
    stats.repairAttempts++;
    stats.deepCandidates++;
    if (sendCandidate(hitPtr, realSize, true, 'repair') !== 1) stats.invalid++;
  }

  function checkHit(hitPtr, rangeEnd) {
    try {
      if (hitPtr.add(0x70).compare(rangeEnd) > 0) { reject('Range'); return; }
      var b4 = hitPtr.add(4).readU8(), b5 = hitPtr.add(5).readU8(), b6 = hitPtr.add(6).readU8();
      if (b4 < 0x30 || b4 > 0x39 || b5 < 0x30 || b5 > 0x39 || b6 < 0x30 || b6 > 0x39) {
        retryWithRepair(hitPtr, rangeEnd, 'Version'); return;
      }
      var ver = (b4 - 0x30) * 100 + (b5 - 0x30) * 10 + (b6 - 0x30);
      if (ver < 35 || ver > 41) { retryWithRepair(hitPtr, rangeEnd, 'Version'); return; }
      var fileSize = hitPtr.add(0x20).readU32();
      var headerSize = hitPtr.add(0x24).readU32();
      var endian = hitPtr.add(0x28).readU32();
      if (endian !== 0x12345678 || headerSize < 0x70 || fileSize < 0x70 || fileSize > MAX_DEX || headerSize > fileSize) {
        retryWithRepair(hitPtr, rangeEnd, 'Header'); return;
      }
      var strSize = hitPtr.add(0x38).readU32(), strOff = hitPtr.add(0x3c).readU32();
      var typeSize = hitPtr.add(0x40).readU32(), typeOff = hitPtr.add(0x44).readU32();
      var protoSize = hitPtr.add(0x48).readU32(), protoOff = hitPtr.add(0x4c).readU32();
      var fieldSize = hitPtr.add(0x50).readU32(), fieldOff = hitPtr.add(0x54).readU32();
      var methodSize = hitPtr.add(0x58).readU32(), methodOff = hitPtr.add(0x5c).readU32();
      var classDefsSize = hitPtr.add(0x60).readU32(), classDefsOff = hitPtr.add(0x64).readU32();
      if (strSize <= 0 || typeSize <= 0 || classDefsSize <= 0) { retryWithRepair(hitPtr, rangeEnd, 'Table'); return; }
      if (badTable(strOff, strSize, 4, fileSize) || badTable(typeOff, typeSize, 4, fileSize)) { retryWithRepair(hitPtr, rangeEnd, 'Table'); return; }
      if (badTable(protoOff, protoSize, 12, fileSize) || badTable(fieldOff, fieldSize, 8, fileSize)) { retryWithRepair(hitPtr, rangeEnd, 'Table'); return; }
      if (badTable(methodOff, methodSize, 8, fileSize) || badTable(classDefsOff, classDefsSize, 32, fileSize)) { retryWithRepair(hitPtr, rangeEnd, 'Table'); return; }
      if (hitPtr.add(fileSize).compare(rangeEnd) > 0) { retryWithRepair(hitPtr, rangeEnd, 'Range'); return; }
      sendCandidate(hitPtr, fileSize, false, 'memory');
    } catch (e) {
      stats.errors++;
    }
  }

  function checkDeepHit(basePtr, rangeEnd, relaxedEndian) {
    try {
      if (basePtr.add(0x70).compare(rangeEnd) > 0) { stats.deepInvalid++; return false; }
      var endian = basePtr.add(0x28).readU32();
      if (!relaxedEndian && endian !== 0x12345678 && endian !== 0x78563412) { stats.deepInvalid++; return false; }
      var strSize = basePtr.add(0x38).readU32();
      var typeSize = basePtr.add(0x40).readU32();
      var classSize = basePtr.add(0x60).readU32();
      if (strSize <= 0 || strSize > 5000000 || typeSize <= 0 || typeSize > 1000000 ||
          classSize <= 0 || classSize > 1000000) { stats.deepInvalid++; return false; }
      var realSize = estimateSize(basePtr, rangeEnd);
      if (realSize <= 0) { stats.deepInvalid++; return false; }
      if (realSize > MAX_DEX) { stats.truncated++; return false; }
      var key = basePtr.toString() + ':' + realSize;
      if (seenDeep[key] || seen[key]) return false;
      stats.deepCandidates++;
      return sendCandidate(basePtr, realSize, true, 'memory') === 1;
    } catch (e) {
      stats.errors++;
      return false;
    }
  }

  function scanRange(range, pattern, pass, handler) {
    var base = range.base;
    var size = range.size;
    var rangeEnd = base.add(size);
    var offset = 0;
    var limitAt = pass === 'std' ? standardDeadline : totalDeadline;
    while (offset < size) {
      if (Date.now() >= limitAt) { stats.timedOut = true; return false; }
      var len = Math.min(CHUNK + 32, size - offset);
      var hits;
      try {
        hits = Memory.scanSync(base.add(offset), len, pattern);
      } catch (e) {
        stats.errors++;
        return true;
      }
      stats.scannedBytes += len;
      for (var i = 0; i < hits.length; i++) handler(hits[i].address, rangeEnd);
      offset += CHUNK;
    }
    return true;
  }

  function collectClassLoaderPaths() {
    var paths = {};
    try {
      var Base = null;
      try { Base = Java.use('dalvik.system.BaseDexClassLoader'); } catch (eBase) {}
        var loaderNames = {};
        var seeds = ['dalvik.system.BaseDexClassLoader', 'dalvik.system.PathClassLoader',
          'dalvik.system.DexClassLoader', 'dalvik.system.DelegateLastClassLoader',
          'dalvik.system.InMemoryDexClassLoader'];
        for (var si = 0; si < seeds.length; si++) loaderNames[seeds[si]] = true;
        // Custom packers (Bangcle enterprise etc.) may use a BaseDexClassLoader
        // subclass that is not in the fixed seed list; enumerate loaded loader classes.
        try {
          Java.enumerateLoadedClasses({
            onMatch: function (name) {
              if (name.indexOf('ClassLoader') >= 0 || /DexLoader|Secneo|bangcle|ijiami|nagaprotect/i.test(name)) {
                loaderNames[name] = true;
              }
            },
            onComplete: function () {}
          });
        } catch (eEnum) {}
        function addPath(p) { if (p) paths[String(p)] = true; }
        function add(loader) {
          stats.classLoaders++;
          try {
            var target = loader;
            if (Base) { try { target = Java.cast(loader, Base); } catch (eCast) {} }
            var pathList = null;
            try { pathList = target.pathList.value; } catch (ePL) {}
            if (!pathList) return;
            var elems = null;
            try { elems = pathList.dexElements.value; } catch (eEl) {}
            if (!elems) return;
            for (var i = 0; i < elems.length; i++) {
              try {
                var el = elems[i];
                var df = null;
                try { df = el.dexFile.value; } catch (eDf) {}
                if (df) {
                  var p = null;
                  try { p = df.getPath(); } catch (e1) {}
                  if (!p) { try { p = df.getName(); } catch (e2) {} }
                  if (p) addPath(p);
                }
                // Some Android versions keep the source File directly on Element.
                try {
                  var pf = el.path.value;
                  if (pf && pf.getAbsolutePath) addPath(pf.getAbsolutePath());
                } catch (eElPath) {}
              } catch (e3) {}
            }
          } catch (e4) {}
        }
        for (var name in loaderNames) {
          try {
            Java.choose(name, {
              onMatch: function (inst) { add(inst); },
              onComplete: function () {}
            });
          } catch (e5) {}
        }
    } catch (e6) {}
    return paths;
  }

  // Packer shells often decrypt DEX files into the app's own files/cache dir
  // before loading them; walk those dirs (without root) for *.dex files.
  function collectAppDataDexPaths() {
    var paths = {};
    try {
      var FileCls = Java.use('java.io.File');
        var roots = [];
        try {
          var ActivityThread = Java.use('android.app.ActivityThread');
          var app = ActivityThread.currentApplication();
          if (app) {
            var ctx = app.getApplicationContext();
            try { roots.push(String(ctx.getFilesDir().getAbsolutePath())); } catch (e1) {}
            try { roots.push(String(ctx.getCacheDir().getAbsolutePath())); } catch (e2) {}
            try { roots.push(String(ctx.getCodeCacheDir().getAbsolutePath())); } catch (e3) {}
          }
        } catch (eApp) {}
        if (PKG) {
          roots.push('/data/user/0/' + PKG + '/files');
          roots.push('/data/user/0/' + PKG + '/cache');
          roots.push('/data/data/' + PKG + '/files');
          roots.push('/data/data/' + PKG + '/cache');
        }
        var visited = 0;
        var seenRoots = {};
        function walk(path, depth) {
          if (!path || seenRoots[path] || visited >= 4000 || depth > 4) return;
          seenRoots[path] = true;
          var dir = null;
          var list = null;
          try { dir = FileCls.${'$'}new(path); list = dir.listFiles(); } catch (eL) { return; }
          if (!list) return;
          for (var i = 0; i < list.length && visited < 4000; i++) {
            visited++;
            try {
              var f = list[i];
              var name = String(f.getName());
              if (f.isDirectory()) {
                if (name === 'lib' || name === 'oat' || name === 'app_webview' ||
                    name === 'databases' || name === 'shared_prefs') continue;
                walk(String(f.getAbsolutePath()), depth + 1);
              } else if (/\.dex$/i.test(name)) {
                paths[String(f.getAbsolutePath())] = true;
                stats.appDataDexFiles++;
              }
            } catch (eF) {}
          }
        }
        for (var r = 0; r < roots.length; r++) walk(roots[r], 0);
    } catch (e7) {}
    return paths;
  }

  function tryPathFile(path) {
    var clean = String(path || '').replace(/\s+\(deleted\)$/, '');
    if (!clean || seenPaths[clean]) return;
    seenPaths[clean] = true;
    var lower = clean.toLowerCase();
    if (/\.(apk|jar|zip|apex|so|oat|art|vdex|odex)$/.test(lower)) return;
    var f = null;
    try {
      f = new File(clean, 'rb');
      f.seek(0, File.SEEK_END);
      var total = f.tell();
      if (total < 0x70) return;
      if (total > MAX_DEX) { stats.truncated++; return; }
      f.seek(0, File.SEEK_SET);
      var chunks = [];
      var remaining = total;
      while (remaining > 0) {
        var want = Math.min(1024 * 1024, remaining);
        var chunk = f.readBytes(want);
        if (!chunk || chunk.byteLength === 0) break;
        chunks.push(chunk);
        remaining -= chunk.byteLength;
      }
      if (remaining > 0) return;
      var out = new Uint8Array(total);
      var offset = 0;
      for (var i = 0; i < chunks.length; i++) {
        out.set(new Uint8Array(chunks[i]), offset);
        offset += chunks[i].byteLength;
      }
      stats.pathFiles++;
      var hasMagic = out[0] === 0x64 && out[1] === 0x65 && out[2] === 0x78 && out[3] === 0x0a;
      var deep = false;
      if (!hasMagic) {
        // Only try header repair for explicit .dex files written by a packer.
        if (!/\.dex$/i.test(lower)) return;
        deep = true;
      }
      if (sentFiles >= MAX_FILES || sentBytes + total > MAX_TOTAL) { stats.truncated++; return; }
      send({ type: 'ah_dex_dump', jobId: jobId, address: clean, size: total, deep: deep, source: 'path' }, out.buffer);
      sentFiles++;
      sentBytes += total;
      stats.sent = sentFiles;
      stats.sentBytes = sentBytes;
      stats.pathSent++;
    } catch (e) {
      stats.errors++;
    } finally {
      if (f) { try { f.close(); } catch (eClose) {} }
    }
  }

  var gatePassed = false;

  function finishWithError(message) {
    gatePassed = true;
    try { send({ type: 'ah_dex_dump_error', jobId: jobId, error: String(message) + (message && message.stack ? '\n' + message.stack : '') }); } catch (_e1) {}
    try { send({ type: 'ah_dex_dump_done', jobId: jobId, stats: stats }); } catch (_e2) {}
  }

  function beginScan(javaDiskPaths) {
    if (gatePassed) return;
    gatePassed = true;
    var diskPaths = javaDiskPaths || {};
    try {
    // 1) Enumerate readable memory ranges; prioritize anonymous / memfd / app-data mappings.
    var targets = [];
    var seenRange = {};
    function addRanges(spec) {
      var rs = [];
      try { rs = Process.enumerateRanges({ protection: spec, coalesce: false }); }
      catch (e) { try { rs = Process.enumerateRanges(spec); } catch (e2) { rs = []; } }
      for (var i = 0; i < rs.length; i++) {
        var r = rs[i];
        var key = r.base.toString() + ':' + r.size;
        if (seenRange[key]) continue;
        seenRange[key] = true;
        if (r.size < 0x70) continue;
        var file = r.file;
        if (file && file.path && isSkippedFile(file.path)) { stats.skippedRanges++; continue; }
        if (r.size > MAX_RANGE) { stats.skippedLargeRanges++; stats.skippedRanges++; continue; }
        if (file && file.path && /\.dex(\s+\(deleted\))?$/i.test(file.path)) {
          stats.mappedDexPaths++;
          if (!/\s+\(deleted\)$/.test(file.path)) diskPaths[file.path] = true;
        }
        targets.push(r);
      }
    }
    addRanges('r--');
    addRanges('rw-');
    addRanges('rwx');
    targets.sort(function (a, b) { return rangePriority(b) - rangePriority(a); });
    stats.ranges = targets.length;

    // 2) Decrypted DEX files still on disk (classloader paths, app data, mapped .dex files).
    stats.pathsFound = Object.keys(diskPaths).length;
    for (var p in diskPaths) {
      if (Date.now() >= totalDeadline) { stats.timedOut = true; break; }
      tryPathFile(p);
    }

    // Pass 1: standard DEX magic, limited to STANDARD_BUDGET so deep search still gets time.
    for (var s = 0; s < targets.length; s++) {
      if (Date.now() >= standardDeadline) { stats.timedOut = true; break; }
      if (!scanRange(targets[s], '64 65 78 0a 30 ?? ?? 00', 'std', function (hit, end) {
        stats.found++;
        checkHit(hit, end);
      })) break;
    }

    // Pass 2: deep search for DEX headers whose magic was wiped or damaged by a packer.
    var deepSpecs = [
      { pattern: '70 00 00 00 78 56 34 12', back: 0x24, corruptMagic: false },
      { pattern: '70 00 00 00 12 34 56 78', back: 0x24, corruptMagic: false }
    ];
    if (BANGCLE) {
      // Bangcle sometimes keeps "dex\n" but destroys the version bytes.
      deepSpecs.push({ pattern: '64 65 78 0a', back: 0x0, corruptMagic: true });
    }
    var deepStopped = false;
    for (var dp = 0; dp < deepSpecs.length && !deepStopped; dp++) {
      var spec = deepSpecs[dp];
      for (var d = 0; d < targets.length; d++) {
        if (Date.now() >= totalDeadline) { stats.timedOut = true; deepStopped = true; break; }
        var okDeep = scanRange(targets[d], spec.pattern, 'deep', function (hit, end) {
          var accepted = checkDeepHit(spec.back ? hit.sub(spec.back) : hit, end, !!spec.corruptMagic);
          if (spec.corruptMagic && accepted) stats.corruptMagicHits++;
        });
        if (!okDeep) { deepStopped = true; break; }
      }
    }
    } catch (e) {
      stats.errors++;
      finishWithError(String(e) + (e && e.stack ? '\n' + e.stack : ''));
      return;
    }
    send({ type: 'ah_dex_dump_done', jobId: jobId, stats: stats });
  }

  stats.javaReady = (typeof Java !== 'undefined');
  if (!stats.javaReady) {
    // No bridge at all (the internal dump script normally always gets the
    // bundled Java bridge); fall back to the legacy pure-memory scan.
    beginScan({});
    return;
  }

  var javaTimer = setTimeout(function () {
    if (gatePassed) return;
    stats.artReady = false;
    stats.javaGateTimedOut = true;
    finishWithError("目标进程没有响应 Java VM 探测（可能不是主进程、是壳的幽灵进程，或进程被系统冻结）");
  }, JAVA_GATE_MS);

  try {
    Java.perform(function () {
      if (gatePassed) return;
      try {
        // Callback runs on a real ART/JVM thread; path collection is synchronous
        // from here so we never read the result objects before they are populated.
        stats.artReady = true;
        var loaderPaths = collectClassLoaderPaths();
        var appPaths = collectAppDataDexPaths();
        var collected = {};
        for (var lp in loaderPaths) collected[lp] = true;
        for (var ap in appPaths) collected[ap] = true;
        try { clearTimeout(javaTimer); } catch (eClear) {}
        // Leave the Java.perform callback before the long memory scan so the
        // scan runs on Frida's JS thread instead of an ART/main callback.
        setTimeout(function () { beginScan(collected); }, 0);
      } catch (eJava) {
        stats.errors++;
        stats.artReady = false;
        try { clearTimeout(javaTimer); } catch (eClear2) {}
        finishWithError("Java VM 探测失败：" + String(eJava));
      }
    });
  } catch (ePerform) {
    stats.errors++;
    stats.artReady = false;
    try { clearTimeout(javaTimer); } catch (eClear3) {}
    finishWithError("Java VM 探测失败：" + String(ePerform));
  }
})();
""".trimIndent()
    }
}

/**
 * Collects binary DEX files sent by [DexDumpScript] over Frida's script-message
 * channel on the GLib callback thread, validates them with [DexParser] and writes
 * deduplicated temp files. `awaitDone` is called from the facade executor.
 */
class DexDumpCollector(
    val jobId: String,
    val pkg: String,
    val pid: Int,
    val tempDir: File,
    private val maxTotalBytes: Long = DexDumpScript.MAX_TOTAL_BYTES.toLong(),
    private val maxFiles: Int = DexDumpScript.MAX_FILES,
    private val parseDex: (ByteArray) -> DexParser.DexFile = { DexParser.parse(it) },
    val packer: String = "auto",
) {
    data class DumpFile(
        val tempPath: String,
        val size: Long,
        val md5: String,
        val classes: Int,
        val methods: Int,
        val address: String,
        val shell: Boolean = false,
        val stubMethods: Int = 0,
        val shellClasses: Int = 0,
    )

    data class DumpResult(
        val jobId: String,
        val pkg: String,
        val pid: Int,
        val ok: Boolean,
        val error: String,
        val durationMs: Long,
        val stats: Map<String, Any?>,
        val files: List<DumpFile>,
        val tempDir: String,
        val packer: String = "auto",
    )

    private val lock = Any()
    private val done = CountDownLatch(1)
    private val files = ArrayList<DumpFile>()
    private val hashes = HashSet<String>()
    private var savedBytes = 0L
    private var duplicates = 0
    private var invalidDex = 0
    private var repaired = 0
    private var writeErrors = 0
    private var firstInvalid = ""
    private var jsStats: JSONObject = JSONObject()
    private val startedAt = System.currentTimeMillis()

    @Volatile
    var error: String = ""
        private set

    @Volatile
    var doneReceived: Boolean = false
        private set

    fun awaitDone(timeoutMs: Long): Boolean = done.await(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)

    fun fail(message: String) {
        synchronized(lock) {
            if (error.isBlank()) error = message.take(800)
        }
        done.countDown()
    }

    /** Called directly from the Frida GLib callback thread — must never block on the facade executor. */
    fun onRawMessage(message: String, data: ByteArray?) {
        val obj = runCatching { JSONObject(message) }.getOrNull() ?: return
        val topType = obj.optString("type", "")
        if (topType == "error") {
            fail(obj.optString("description", "脱壳脚本执行错误"))
            return
        }
        val payload = obj.optJSONObject("payload") ?: obj
        when (payload.optString("type", "")) {
            "ah_dex_dump" -> onDex(payload, data)
            "ah_dex_dump_error" -> fail(payload.optString("error", "脱壳脚本执行失败"))
            "ah_dex_dump_done" -> {
                synchronized(lock) {
                    jsStats = payload.optJSONObject("stats") ?: JSONObject()
                    doneReceived = true
                }
                done.countDown()
            }
        }
    }

    private fun onDex(payload: JSONObject, data: ByteArray?) {
        if (payload.optString("jobId", "") != jobId) return
        if (data == null || data.isEmpty()) {
            synchronized(lock) {
                invalidDex++
                if (firstInvalid.isBlank()) firstInvalid = "empty data in payload"
            }
            return
        }
        val address = payload.optString("address", "")
        val deep = payload.optBoolean("deep", false)
        // Deep candidates may have their magic / header fields wiped by a packer;
        // repair before validating with DexParser.
        val bytes = if (deep) {
            val fixed = DexHeaderRepair.repair(data)
            if (fixed == null) {
                synchronized(lock) {
                    invalidDex++
                    if (firstInvalid.isBlank()) firstInvalid = "header repair failed at $address (${data.size} bytes)"
                }
                return
            }
            fixed
        } else {
            data
        }
        val wasRepaired = deep && !bytes.contentEquals(data)
        val md5 = md5Hex(bytes)
        synchronized(lock) {
            if (md5 in hashes) {
                duplicates++
                return
            }
            if (files.size >= maxFiles || savedBytes + bytes.size > maxTotalBytes) {
                duplicates++ // count as not saved; JS already tracks truncation
                return
            }
            val parsed = try {
                parseDex(bytes)
            } catch (t: Throwable) {
                invalidDex++
                if (firstInvalid.isBlank()) {
                    firstInvalid = "parse failed at $address: ${t.message ?: t.javaClass.simpleName}".take(220)
                }
                return
            }
            try {
                if (!tempDir.exists() && !tempDir.mkdirs()) throw java.io.IOException("无法创建临时目录")
                val out = File(tempDir, "dex_${files.size + 1}.dex")
                out.writeBytes(bytes)
                val analysis = runCatching { PackerProfiles.analyze(packer, parsed) }
                    .getOrDefault(PackerProfiles.DexAnalysis(false, 0, 0))
                files.add(
                    DumpFile(
                        out.absolutePath, bytes.size.toLong(), md5, parsed.classes.size, parsed.methodCount, address,
                        analysis.shell, analysis.stubMethods, analysis.shellClasses,
                    )
                )
                hashes.add(md5)
                savedBytes += bytes.size
                if (wasRepaired) repaired++
            } catch (t: Throwable) {
                writeErrors++
            }
        }
    }

    fun finish(): DumpResult {
        val stats = LinkedHashMap<String, Any?>()
        synchronized(lock) {
            val keys = jsStats.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                stats[k] = jsStats.opt(k)
            }
            stats["saved"] = files.size
            stats["duplicates"] = duplicates
            stats["invalidDex"] = invalidDex
            stats["repaired"] = repaired
            stats["writeErrors"] = writeErrors
            stats["savedBytes"] = savedBytes
            stats["shellDexes"] = files.count { it.shell }
            stats["stubMethods"] = files.sumOf { it.stubMethods }
            if (firstInvalid.isNotBlank()) stats["firstInvalid"] = firstInvalid
        }
        val err = error
        return DumpResult(
            jobId = jobId,
            pkg = pkg,
            pid = pid,
            ok = err.isBlank() && doneReceived,
            error = err,
            durationMs = System.currentTimeMillis() - startedAt,
            stats = stats,
            files = synchronized(lock) { files.toList() },
            tempDir = tempDir.absolutePath,
            packer = packer,
        )
    }

    companion object {
        fun md5Hex(bytes: ByteArray): String {
            val d = MessageDigest.getInstance("MD5").digest(bytes)
            val sb = StringBuilder(d.size * 2)
            for (b in d) sb.append("%02x".format(b.toInt() and 0xFF))
            return sb.toString()
        }
    }
}

/** Persists dumped DEX batches under `<filesDir>/dex_dump/<pkg>/<batchId>/` and reads/parses them. */
class DexDumpStore(private val rootDir: File, private val exportDir: File) {
    private val pkgRe = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val batchRe = Regex("^b[0-9a-z]{4,40}$")
    private val fileRe = Regex("^dex_\\d{1,4}\\.dex$")

    private fun validPkg(pkg: String): String {
        if (!pkgRe.matches(pkg)) throw CoreException("INVALID_PKG", "invalid package name: $pkg")
        return pkg
    }

    private fun batchDir(pkg: String, batchId: String): File {
        if (!batchRe.matches(batchId)) throw CoreException("INVALID_ARGUMENT", "invalid dump batch: $batchId")
        return File(File(rootDir, validPkg(pkg)), batchId)
    }

    fun saveDump(pkg: String, r: DexDumpCollector.DumpResult, source: String = "manual"): Map<String, Any?> {
        validPkg(pkg)
        val src = if (source == "auto") "auto" else "manual"
        val tmpDir = File(r.tempDir)
        try {
            if (!r.ok && r.files.isEmpty()) {
                throw CoreException(
                    "DEX_DUMP_FAILED",
                    r.error.ifBlank { "脱壳失败" },
                    "请确认目标应用正在运行且已成功注入；本次统计：${statsLine(r.stats)}" +
                        "；请先把目标应用各页面点一遍让业务类加载后再试，或查看软件内日志了解详情",
                )
            }
            if (r.files.isEmpty()) {
                val timedOut = r.stats["timedOut"] == true
                return mapOf(
                    "ok" to true,
                    "saved" to 0,
                    "batch" to null,
                    "stats" to r.stats,
                    "durationMs" to r.durationMs,
                    "source" to src,
                    "message" to if (timedOut) {
                        "扫描超时（仅扫描了部分内存），未在内存中找到可导出的 DEX"
                    } else {
                        "扫描完成，但未在内存中找到可导出的 DEX"
                    },
                )
            }
            val pkgDir = File(rootDir, pkg)
            if (!pkgDir.exists() && !pkgDir.mkdirs()) throw CoreException("DEX_DUMP_SAVE_FAILED", "无法创建脱壳目录")
            var batchId = "b" + java.lang.Long.toString(System.currentTimeMillis(), 36)
            var suffix = 0
            while (File(pkgDir, batchId).exists()) {
                suffix++
                batchId = "b" + java.lang.Long.toString(System.currentTimeMillis(), 36) + suffix.toString(36)
            }
            val dir = File(pkgDir, batchId)
            if (!dir.mkdirs()) throw CoreException("DEX_DUMP_SAVE_FAILED", "无法创建批次目录")
            try {
                val dexArr = JSONArray()
                for ((idx, f) in r.files.withIndex()) {
                    val tempDex = File(f.tempPath)
                    if (!tempDex.exists()) continue
                    val name = "dex_${idx + 1}.dex"
                    val dst = File(dir, name)
                    if (!tempDex.renameTo(dst)) tempDex.copyTo(dst, overwrite = true)
                    dexArr.put(JSONObject().apply {
                        put("file", name)
                        put("size", f.size)
                        put("md5", f.md5)
                        put("classes", f.classes)
                        put("methods", f.methods)
                        put("address", f.address)
                        put("shell", f.shell)
                        put("stubMethods", f.stubMethods)
                        put("shellClasses", f.shellClasses)
                    })
                }
                val statsObj = JSONObject()
                for ((k, v) in r.stats) statsObj.put(k, v)
                val meta = JSONObject().apply {
                    put("id", batchId)
                    put("pkg", pkg)
                    put("pid", r.pid)
                    put("createdAt", System.currentTimeMillis())
                    put("durationMs", r.durationMs)
                    put("source", src)
                    put("packer", r.packer.ifBlank { PackerProfiles.AUTO })
                    put("packerLabel", PackerProfiles.labelFor(r.packer.ifBlank { PackerProfiles.AUTO }))
                    put("stats", statsObj)
                    put("totalBytes", dexArr.length().let { n -> (0 until n).sumOf { dexArr.getJSONObject(it).optLong("size") } })
                    put("dexes", dexArr)
                }
                File(dir, "meta.json").writeText(meta.toString(2))
                pruneBatches(pkgDir)
                return mapOf(
                    "ok" to true,
                    "saved" to dexArr.length(),
                    "batch" to meta.toMap(),
                    "stats" to r.stats,
                    "durationMs" to r.durationMs,
                    "source" to src,
                    "message" to "已提取 ${dexArr.length()} 个 DEX" +
                        (r.files.sumOf { it.stubMethods }.let { if (it > 0) "（提示：$it 个方法疑似被抽取，代码未还原）" else "" }) +
                        if (r.ok) "" else "（扫描未完整结束，已保存已找到的部分：${r.error.take(80)}）",
                    "warning" to if (r.ok) "" else r.error.take(300),
                )
            } catch (t: Throwable) {
                dir.deleteRecursively()
                if (t is CoreException) throw t
                throw CoreException("DEX_DUMP_SAVE_FAILED", t.message ?: "保存脱壳结果失败")
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun pruneBatches(pkgDir: File) {
        val dirs = pkgDir.listFiles { f -> f.isDirectory && batchRe.matches(f.name) } ?: return
        val sorted = dirs.sortedByDescending { readMeta(it)?.optLong("createdAt") ?: it.lastModified() }
        sorted.drop(MAX_BATCHES).forEach { runCatching { it.deleteRecursively() } }
    }

    private fun readMeta(dir: File): JSONObject? {
        val f = File(dir, "meta.json")
        if (!f.exists()) return null
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    fun list(pkg: String): Map<String, Any?> {
        val pkgDir = File(rootDir, validPkg(pkg))
        val dirs = pkgDir.listFiles { f -> f.isDirectory && batchRe.matches(f.name) } ?: emptyArray()
        val batches = dirs.mapNotNull { dir ->
            readMeta(dir)?.let { meta ->
                // Only expose files that still exist.
                val dexes = meta.optJSONArray("dexes") ?: JSONArray()
                val kept = JSONArray()
                for (i in 0 until dexes.length()) {
                    val d = dexes.optJSONObject(i) ?: continue
                    val name = d.optString("file")
                    if (fileRe.matches(name) && File(dir, name).isFile) kept.put(d)
                }
                meta.put("dexes", kept)
                if (!meta.has("source")) meta.put("source", "manual")
                meta.toMap()
            }
        }.sortedByDescending { (it["createdAt"] as? Number)?.toLong() ?: 0L }
        return mapOf("pkg" to pkg, "batches" to batches)
    }

    fun parse(pkg: String, batchId: String, file: String, query: String, limit: Int): Map<String, Any?> {
        if (!fileRe.matches(file)) throw CoreException("INVALID_ARGUMENT", "invalid dex file: $file")
        val dir = batchDir(pkg, batchId)
        val dexFile = File(dir, file)
        if (!dexFile.isFile) throw CoreException("DEX_NOT_FOUND", "脱壳文件不存在：$file", "可能已被删除，请重新脱壳")
        val bytes = try {
            dexFile.readBytes()
        } catch (t: Throwable) {
            throw CoreException("DEX_READ_FAILED", t.message ?: "读取脱壳 DEX 失败")
        }
        val dex = try {
            DexParser.parse(bytes)
        } catch (t: Throwable) {
            throw CoreException("DEX_PARSE_FAILED", t.message ?: "invalid dex file")
        }
        return mapOf("ok" to true, "pkg" to pkg, "batch" to batchId, "file" to file) +
            com.andhook.app.core.hook.DexView.classesPayload(dex, query, limit)
    }

    fun delete(pkg: String, batchId: String): Map<String, Any?> {
        val dir = batchDir(pkg, batchId)
        val existed = dir.exists()
        if (existed) dir.deleteRecursively()
        return mapOf("ok" to true, "pkg" to pkg, "batch" to batchId, "deleted" to existed)
    }

    fun zipBatch(pkg: String, batchId: String): File {
        val dir = batchDir(pkg, batchId)
        val meta = readMeta(dir) ?: throw CoreException("DEX_NOT_FOUND", "脱壳批次不存在：$batchId")
        if (!exportDir.exists() && !exportDir.mkdirs()) throw CoreException("DEX_EXPORT_FAILED", "无法创建导出目录")
        val name = "andhook-dump-$pkg-$batchId.zip"
        val out = File(exportDir, name)
        try {
            ZipOutputStream(out.outputStream().buffered()).use { zos ->
                zos.putNextEntry(ZipEntry("meta.json"))
                zos.write(meta.toString(2).toByteArray(Charsets.UTF_8))
                zos.closeEntry()
                val dexes = meta.optJSONArray("dexes") ?: JSONArray()
                for (i in 0 until dexes.length()) {
                    val d = dexes.optJSONObject(i) ?: continue
                    val fname = d.optString("file")
                    if (!fileRe.matches(fname)) continue
                    val src = File(dir, fname)
                    if (!src.isFile) continue
                    zos.putNextEntry(ZipEntry(fname))
                    src.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        } catch (t: Throwable) {
            out.delete()
            throw CoreException("DEX_EXPORT_FAILED", t.message ?: "打包脱壳结果失败")
        }
        val old = exportDir.listFiles { f -> f.isFile && f.name.startsWith("andhook-dump-") } ?: emptyArray()
        old.sortedByDescending { it.lastModified() }.drop(MAX_EXPORTS).forEach { runCatching { it.delete() } }
        return out
    }

    companion object {
        const val MAX_BATCHES = 8
        const val MAX_EXPORTS = 5

        fun statsLine(stats: Map<String, Any?>): String {
            val keys = listOf(
                "ranges", "scannedBytes", "skippedRanges", "skippedLargeRanges",
                "found", "deepCandidates", "deepInvalid", "repairAttempts", "corruptMagicHits",
                "javaReady", "artReady", "javaGateTimedOut", "classLoaders", "pathsFound", "pathFiles", "pathSent", "mappedDexPaths",
                "appDataDexFiles", "rejectVersion", "rejectHeader", "rejectTable", "rejectRange",
                "sent", "sentBytes", "saved", "repaired", "shellDexes", "stubMethods", "duplicates",
                "invalid", "invalidDex", "truncated", "errors", "timedOut", "firstInvalid",
            )
            return keys.filter { stats.containsKey(it) }.joinToString(" ") { k ->
                val v = stats[k]
                "$k=${if (v is Double && v == v.toLong().toDouble()) v.toLong() else v}"
            }.ifBlank { "无" }
        }
    }
}
