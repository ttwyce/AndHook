package com.andhook.app.core.hook

import com.andhook.app.core.model.Settings
import org.json.JSONObject

/**
 * Generates the first-wave extension script (DESIGN §3.3) from a normalized ExtensionConfig.
 * The generated JS is appended to the per-app generated bundle (see HookSource) and runs
 * inside Java.perform with the frida-java-bridge prelude already loaded.
 *
 * Supported subset: all, recordSettings, base64, messageDigest, hmac, cipher, recordToast,
 * recordDialog, cancelDialog, recordSignature, guiseSign, filterClipboard, exitConfig,
 * fileMonitor, detectVpn, blockAdb.
 */
object ExtensionJs {
    private const val DOLLAR = "$"

    private val HEADER = """
// AndHook extensions script
(function () {
  var EXT = __EXT_JSON__;
  if (typeof Java === 'undefined') {
    console.log('[AndHook ext] Java bridge unavailable');
    try { send({ type: '__AH_READY', stage: 'extensions', ok: false, detail: 'Java bridge unavailable' }); } catch (e) {}
    try { send({ type: 'EXT_STATUS', ok: false, okCount: 0, failCount: 0, result: 'Java bridge 未就绪（请开启 prelude）' }); } catch (e) {}
    return;
  }
  Java.perform(function () {
    var __ah_wantStack = __WANT_STACK__;
    var __ah_str = function (x) {
      try { return (x === null || x === undefined) ? 'null' : String(x); } catch (e) { return '<unprintable>'; }
    };
    var __ah_b64 = function (bytes) {
      try {
        if (bytes === null || bytes === undefined) return 'null';
        return Java.use('android.util.Base64').encodeToString(bytes, 2);
      } catch (e) { return '<' + e + '>'; }
    };
    var __ah_stack = function () {
      try { return Java.use('android.util.Log').getStackTraceString(Java.use('java.lang.Exception').${DOLLAR}new()); } catch (e) { return ''; }
    };
    var __ah_rec = function (type, subType, cls, method, params, result) {
      try {
        var o = { type: type, subType: subType, className: cls, methodName: method, params: params, result: result };
        if (__ah_wantStack) { var s = __ah_stack(); if (s) o.stack = s; }
        send(o);
      } catch (e) {}
    };
    var __ah_extOk = 0;
    var __ah_extFail = 0;
    var __ah_extFailed = [];
    var __ah_extDone = function (name) { __ah_extOk++; };
    var __ah_extFailHook = function (name, e) {
      __ah_extFail++;
      __ah_extFailed.push(name + ': ' + __ah_str(e));
      console.log('[AndHook ext] ' + name + ' hook failed: ' + e);
      try { send({ type: 'ERROR', subType: 'ext_install', className: name, result: __ah_str(e) }); } catch (e2) {}
    };
"""
    private val BLOCK_BASE64 = """
    // ---- base64 ----
    if (EXT.base64 === true) {
      try {
        var B64 = Java.use('android.util.Base64');
        var __b64e = B64.encodeToString.overload('[B', 'int');
        __b64e.implementation = function (input, flags) {
          var r = this.encodeToString(input, flags);
          __ah_rec('EXT_ALGO', 'base64', 'android.util.Base64', 'encodeToString', [__ah_b64(input), flags], __ah_str(r));
          return r;
        };
        var __b64e2 = B64.encode.overload('[B', 'int');
        __b64e2.implementation = function (input, flags) {
          var r = this.encode(input, flags);
          __ah_rec('EXT_ALGO', 'base64', 'android.util.Base64', 'encode', [__ah_b64(input), flags], __ah_b64(r));
          return r;
        };
        var __b64d = B64.decode.overload('java.lang.String', 'int');
        __b64d.implementation = function (str, flags) {
          var r = this.decode(str, flags);
          __ah_rec('EXT_ALGO', 'base64', 'android.util.Base64', 'decode', [__ah_str(str), flags], __ah_b64(r));
          return r;
        };
        var __b64d2 = B64.decode.overload('[B', 'int');
        __b64d2.implementation = function (input, flags) {
          var r = this.decode(input, flags);
          __ah_rec('EXT_ALGO', 'base64', 'android.util.Base64', 'decode', [__ah_b64(input), flags], __ah_b64(r));
          return r;
        };
        __ah_extDone('base64');
      } catch (e) {
        __ah_extFailHook('base64', e);
      }
    }
"""
    private val BLOCK_MESSAGEDIGEST = """
    // ---- messageDigest ----
    if (EXT.messageDigest && EXT.messageDigest.enable === true) {
      try {
        var MD = Java.use('java.security.MessageDigest');
        var __ah_mdAllowed = function (alg) {
          var a = String(alg).toLowerCase().replace(/[^a-z0-9]/g, '');
          if (a.indexOf('md5') >= 0) return EXT.messageDigest.md5 === true;
          if (a.indexOf('sha1') >= 0 || a === 'sha') return EXT.messageDigest.sha1 === true;
          if (a.indexOf('sha256') >= 0) return EXT.messageDigest.sha256 === true;
          if (a.indexOf('sha512') >= 0) return EXT.messageDigest.sha512 === true;
          if (a.indexOf('sm3') >= 0) return EXT.messageDigest.sm3 === true;
          return false;
        };
        var __md0 = MD.digest.overload();
        __md0.implementation = function () {
          var r = this.digest();
          try {
            if (__ah_mdAllowed(this.getAlgorithm())) {
              __ah_rec('EXT_ALGO', 'messageDigest', 'java.security.MessageDigest', 'digest', [__ah_str(this.getAlgorithm())], __ah_b64(r));
            }
          } catch (e2) {}
          return r;
        };
        var __md1 = MD.digest.overload('[B');
        __md1.implementation = function (input) {
          var r = this.digest(input);
          try {
            if (__ah_mdAllowed(this.getAlgorithm())) {
              __ah_rec('EXT_ALGO', 'messageDigest', 'java.security.MessageDigest', 'digest', [__ah_str(this.getAlgorithm()), __ah_b64(input)], __ah_b64(r));
            }
          } catch (e2) {}
          return r;
        };
        __ah_extDone('messageDigest');
      } catch (e) {
        __ah_extFailHook('messageDigest', e);
      }
    }
"""
    private val BLOCK_HMAC = """
    // ---- hmac ----
    if (EXT.hmac && EXT.hmac.enable === true) {
      try {
        var Mac = Java.use('javax.crypto.Mac');
        var __ah_macAllowed = function (alg) {
          var a = String(alg).toLowerCase().replace(/[^a-z0-9]/g, '');
          if (a.indexOf('hmac') >= 0) a = a.replace(/^hmac/, '');
          if (a.indexOf('md5') >= 0) return EXT.hmac.md5 === true;
          if (a.indexOf('sha1') >= 0 || a === 'sha') return EXT.hmac.sha1 === true;
          if (a.indexOf('sha256') >= 0) return EXT.hmac.sha256 === true;
          if (a.indexOf('sm3') >= 0) return EXT.hmac.sm3 === true;
          return false;
        };
        var __mac0 = Mac.doFinal.overload();
        __mac0.implementation = function () {
          var r = this.doFinal();
          try {
            if (__ah_macAllowed(this.getAlgorithm())) {
              __ah_rec('EXT_ALGO', 'hmac', 'javax.crypto.Mac', 'doFinal', [__ah_str(this.getAlgorithm())], __ah_b64(r));
            }
          } catch (e2) {}
          return r;
        };
        var __mac1 = Mac.doFinal.overload('[B');
        __mac1.implementation = function (input) {
          var r = this.doFinal(input);
          try {
            if (__ah_macAllowed(this.getAlgorithm())) {
              __ah_rec('EXT_ALGO', 'hmac', 'javax.crypto.Mac', 'doFinal', [__ah_str(this.getAlgorithm()), __ah_b64(input)], __ah_b64(r));
            }
          } catch (e2) {}
          return r;
        };
        __ah_extDone('hmac');
      } catch (e) {
        __ah_extFailHook('hmac', e);
      }
    }
"""
    private val BLOCK_CIPHER = """
    // ---- cipher ----
    if (EXT.cipher && EXT.cipher.enable === true) {
      try {
        var Cipher = Java.use('javax.crypto.Cipher');
        var __ah_cipherAllowed = function (alg) {
          var a = String(alg).toLowerCase();
          if (a.indexOf('aes') >= 0) return EXT.cipher.aes === true;
          if (a.indexOf('desede') >= 0 || a.indexOf('3des') >= 0 || a.indexOf('tripledes') >= 0) return EXT.cipher.des3 === true;
          if (a.indexOf('des') >= 0) return EXT.cipher.des === true;
          if (a.indexOf('rsa') >= 0) return EXT.cipher.rsa === true;
          if (a.indexOf('sm2') >= 0) return EXT.cipher.sm2 === true;
          if (a.indexOf('sm4') >= 0) return EXT.cipher.sm4 === true;
          if (a.indexOf('chacha') >= 0) return EXT.cipher.chacha20 === true;
          if (a.indexOf('rc4') >= 0 || a.indexOf('arc4') >= 0) return EXT.cipher.rc4 === true;
          if (a.indexOf('pbe') >= 0) return EXT.cipher.pbe === true;
          return EXT.cipher.other === true;
        };
        var __cipher1 = Cipher.doFinal.overload('[B');
        __cipher1.implementation = function (input) {
          var r = this.doFinal(input);
          try {
            if (__ah_cipherAllowed(this.getAlgorithm())) {
              __ah_rec('EXT_ALGO', 'cipher', 'javax.crypto.Cipher', 'doFinal', [__ah_str(this.getAlgorithm()), __ah_b64(input)], __ah_b64(r));
            }
          } catch (e2) {}
          return r;
        };
        var __cipher2 = Cipher.doFinal.overload('[B', 'int', 'int');
        __cipher2.implementation = function (input, off, len) {
          var r = this.doFinal(input, off, len);
          try {
            if (__ah_cipherAllowed(this.getAlgorithm())) {
              __ah_rec('EXT_ALGO', 'cipher', 'javax.crypto.Cipher', 'doFinal', [__ah_str(this.getAlgorithm()), __ah_b64(input), off, len], __ah_b64(r));
            }
          } catch (e2) {}
          return r;
        };
        __ah_extDone('cipher');
      } catch (e) {
        __ah_extFailHook('cipher', e);
      }
    }
"""
    private val BLOCK_TOAST = """
    // ---- recordToast ----
    if (EXT.recordToast === true) {
      try {
        var Toast = Java.use('android.widget.Toast');
        var __toast1 = Toast.makeText.overload('android.content.Context', 'java.lang.CharSequence', 'int');
        __toast1.implementation = function (ctx, text, duration) {
          try { __ah_rec('EXT_TOAST', 'makeText', 'android.widget.Toast', 'makeText', [__ah_str(text), duration], ''); } catch (e2) {}
          return this.makeText(ctx, text, duration);
        };
        var __toast2 = Toast.makeText.overload('android.content.Context', 'int', 'int');
        __toast2.implementation = function (ctx, resId, duration) {
          try { __ah_rec('EXT_TOAST', 'makeText', 'android.widget.Toast', 'makeText', ['resId=' + resId, duration], ''); } catch (e2) {}
          return this.makeText(ctx, resId, duration);
        };
        __ah_extDone('recordToast');
      } catch (e) {
        __ah_extFailHook('recordToast', e);
      }
    }
"""
    private val BLOCK_DIALOG = """
    // ---- recordDialog / cancelDialog ----
    if (EXT.recordDialog === true || EXT.cancelDialog === true) {
      try {
        var Dialog = Java.use('android.app.Dialog');
        var __dlgShow = Dialog.show.overload();
        __dlgShow.implementation = function () {
          var cancel = EXT.cancelDialog === true;
          try {
            var cls = 'android.app.Dialog';
            try { cls = String(this.getClass().getName()); } catch (e3) {}
            __ah_rec('EXT_DIALOG', cancel ? 'cancel' : 'show', cls, 'show', [], cancel ? 'cancelled' : '');
          } catch (e2) {}
          if (cancel) return;
          return this.show();
        };
        __ah_extDone('dialog');
      } catch (e) {
        __ah_extFailHook('dialog', e);
      }
    }
"""
    private val BLOCK_SIGNATURE = """
    // ---- recordSignature / guiseSign ----
    if (EXT.recordSignature === true || (EXT.guiseSign && EXT.guiseSign.enabled === true)) {
      try {
        var Sig = Java.use('android.content.pm.Signature');
        var __ah_guiseBytes = null;
        if (EXT.guiseSign && EXT.guiseSign.enabled === true && EXT.guiseSign.entries && EXT.guiseSign.entries.length > 0) {
          try {
            var entry = EXT.guiseSign.entries[0];
            if (entry && entry.base64) {
              __ah_guiseBytes = Java.use('android.util.Base64').decode(String(entry.base64), 0);
            } else if (entry && entry.hex) {
              var clean = String(entry.hex).replace(/[^0-9a-fA-F]/g, '');
              var bytes = [];
              for (var i = 0; i + 1 < clean.length; i += 2) {
                var b = parseInt(clean.substr(i, 2), 16);
                bytes.push(b > 127 ? b - 256 : b);
              }
              __ah_guiseBytes = Java.array('byte', bytes);
            }
          } catch (e2) {
            __ah_guiseBytes = null;
          }
        }
        var __sigBytes = Sig.toByteArray.overload();
        __sigBytes.implementation = function () {
          var r = this.toByteArray();
          if (__ah_guiseBytes !== null) {
            try { __ah_rec('EXT_ALGO', 'guiseSign', 'android.content.pm.Signature', 'toByteArray', [__ah_b64(r)], __ah_b64(__ah_guiseBytes)); } catch (e2) {}
            return __ah_guiseBytes;
          }
          if (EXT.recordSignature === true) {
            try { __ah_rec('EXT_ALGO', 'signature', 'android.content.pm.Signature', 'toByteArray', [], __ah_b64(r)); } catch (e2) {}
          }
          return r;
        };
        var __sigChars = Sig.toCharsString.overload();
        __sigChars.implementation = function () {
          var r = this.toCharsString();
          if (EXT.recordSignature === true) {
            try { __ah_rec('EXT_ALGO', 'signature', 'android.content.pm.Signature', 'toCharsString', [], __ah_str(r)); } catch (e2) {}
          }
          return r;
        };
        __ah_extDone('signature');
      } catch (e) {
        __ah_extFailHook('signature', e);
      }
    }
"""
    private val BLOCK_CLIPBOARD = """
    // ---- filterClipboard ----
    if (EXT.filterClipboard && EXT.filterClipboard.enabled === true) {
      try {
        var CM = Java.use('android.content.ClipboardManager');
        var __ah_clipText = function (clip) {
          try {
            if (clip === null) return 'null';
            var text = '';
            try {
              var desc = clip.getDescription();
              var label = desc !== null ? desc.getLabel() : null;
              if (label !== null && label !== undefined) text = String(label);
            } catch (e3) {}
            try {
              if (clip.getItemCount() > 0) {
                var t = clip.getItemAt(0).getText();
                if (t !== null && t !== undefined) text = (text + ' ' + String(t)).replace(/^\s+/, '');
              }
            } catch (e4) {}
            return text.length > 0 ? text : String(clip);
          } catch (e) {
            return String(clip);
          }
        };
        var __ah_clipBlocked = function (text) {
          var kws = EXT.filterClipboard.filterKeywords || [];
          for (var i = 0; i < kws.length; i++) {
            if (String(text).indexOf(String(kws[i])) >= 0) return true;
          }
          return false;
        };
        var __clipGet = CM.getPrimaryClip.overload();
        __clipGet.implementation = function () {
          var r = this.getPrimaryClip();
          var text = __ah_clipText(r);
          if (EXT.filterClipboard.record === true) {
            try { __ah_rec('EXT_CLIP', 'read', 'android.content.ClipboardManager', 'getPrimaryClip', [], text); } catch (e2) {}
          }
          if (EXT.filterClipboard.blockRead === true || __ah_clipBlocked(text)) return null;
          return r;
        };
        var __clipSet = CM.setPrimaryClip.overload('android.content.ClipData');
        __clipSet.implementation = function (clip) {
          var text = __ah_clipText(clip);
          if (EXT.filterClipboard.record === true) {
            try { __ah_rec('EXT_CLIP', 'write', 'android.content.ClipboardManager', 'setPrimaryClip', [text], ''); } catch (e2) {}
          }
          if (EXT.filterClipboard.blockWrite === true || __ah_clipBlocked(text)) return;
          return this.setPrimaryClip(clip);
        };
        var __clipHas = CM.hasPrimaryClip.overload();
        __clipHas.implementation = function () {
          var r = this.hasPrimaryClip();
          if (EXT.filterClipboard.blockRead === true) return false;
          return r;
        };
        __ah_extDone('filterClipboard');
      } catch (e) {
        __ah_extFailHook('filterClipboard', e);
      }
    }
"""
    private val BLOCK_EXIT = """
    // ---- exitConfig ----
    if (EXT.exitConfig && EXT.exitConfig.enable === true) {
      try {
        var __ah_allowExit = EXT.exitConfig.exit === true || EXT.exitConfig.kill === true;
        var SystemJ = Java.use('java.lang.System');
        var __sysExit = SystemJ.exit.overload('int');
        __sysExit.implementation = function (code) {
          try { __ah_rec('EXT_EXIT', 'exit', 'java.lang.System', 'exit', [code], __ah_allowExit ? 'allowed' : 'blocked'); } catch (e2) {}
          if (__ah_allowExit) return this.exit(code);
        };
        var ProcessJ = Java.use('android.os.Process');
        var __procKill = ProcessJ.killProcess.overload('int');
        __procKill.implementation = function (pid) {
          try { __ah_rec('EXT_EXIT', 'killProcess', 'android.os.Process', 'killProcess', [pid], __ah_allowExit ? 'allowed' : 'blocked'); } catch (e2) {}
          if (__ah_allowExit) return this.killProcess(pid);
        };
        var RuntimeJ = Java.use('java.lang.Runtime');
        var __rtExit = RuntimeJ.exit.overload('int');
        __rtExit.implementation = function (code) {
          try { __ah_rec('EXT_EXIT', 'exit', 'java.lang.Runtime', 'exit', [code], __ah_allowExit ? 'allowed' : 'blocked'); } catch (e2) {}
          if (__ah_allowExit) return this.exit(code);
        };
        __ah_extDone('exitConfig');
      } catch (e) {
        __ah_extFailHook('exitConfig', e);
      }
    }
"""
    private val BLOCK_FILE = """
    // ---- fileMonitor ----
    if (EXT.fileMonitor && EXT.fileMonitor.enable === true) {
      try {
        var FIS = Java.use('java.io.FileInputStream');
        var __fisInit = FIS.${DOLLAR}init.overload('java.lang.String');
        __fisInit.implementation = function (path) {
          if (EXT.fileMonitor.recordRead === true) {
            try { __ah_rec('EXT_FILE', 'read', 'java.io.FileInputStream', '<init>', [String(path)], ''); } catch (e2) {}
          }
          return this.${DOLLAR}init(path);
        };
        var FOS = Java.use('java.io.FileOutputStream');
        var __fosInit = FOS.${DOLLAR}init.overload('java.lang.String');
        __fosInit.implementation = function (path) {
          if (EXT.fileMonitor.recordWrite === true || EXT.fileMonitor.recordCreate === true) {
            try { __ah_rec('EXT_FILE', 'write', 'java.io.FileOutputStream', '<init>', [String(path)], ''); } catch (e2) {}
          }
          return this.${DOLLAR}init(path);
        };
        var FileJ = Java.use('java.io.File');
        var __fileDelete = FileJ.delete.overload();
        __fileDelete.implementation = function () {
          if (EXT.fileMonitor.recordDelete === true) {
            try { __ah_rec('EXT_FILE', 'delete', 'java.io.File', 'delete', [String(this.getAbsolutePath())], ''); } catch (e2) {}
          }
          return this.delete();
        };
        var __fileCreate = FileJ.createNewFile.overload();
        __fileCreate.implementation = function () {
          if (EXT.fileMonitor.recordCreate === true) {
            try { __ah_rec('EXT_FILE', 'create', 'java.io.File', 'createNewFile', [String(this.getAbsolutePath())], ''); } catch (e2) {}
          }
          return this.createNewFile();
        };
        __ah_extDone('fileMonitor');
      } catch (e) {
        __ah_extFailHook('fileMonitor', e);
      }
    }
"""
    private val BLOCK_VPN = """
    // ---- detectVpn ----
    if (EXT.detectVpn === true) {
      try {
        var NC = Java.use('android.net.NetworkCapabilities');
        var __ncHas = NC.hasTransport.overload('int');
        __ncHas.implementation = function (type) {
          var r = this.hasTransport(type);
          if (type === 4) {
            try { __ah_rec('EXT_ALGO', 'vpn', 'android.net.NetworkCapabilities', 'hasTransport', ['vpn'], r); } catch (e2) {}
          }
          return r;
        };
        var NI = Java.use('java.net.NetworkInterface');
        var __niName = NI.getName.overload();
        __niName.implementation = function () {
          var r = this.getName();
          try {
            var n = String(r);
            if (n.indexOf('tun') === 0 || n.indexOf('ppp') === 0 || n.indexOf('wg') === 0) {
              __ah_rec('EXT_ALGO', 'vpn', 'java.net.NetworkInterface', 'getName', [], n);
            }
          } catch (e2) {}
          return r;
        };
        __ah_extDone('detectVpn');
      } catch (e) {
        __ah_extFailHook('detectVpn', e);
      }
    }
"""
    private val BLOCK_ADB = """
    // ---- blockAdb ----
    if (EXT.blockAdb === true) {
      try {
        var SettingsGlobal = Java.use('android.provider.Settings${DOLLAR}Global');
        var __sgGetInt = SettingsGlobal.getInt.overload('android.content.ContentResolver', 'java.lang.String', 'int');
        __sgGetInt.implementation = function (cr, name, def) {
          if (String(name) === 'adb_enabled') {
            try { __ah_rec('EXT_ALGO', 'blockAdb', 'android.provider.Settings${DOLLAR}Global', 'getInt', [String(name)], '0'); } catch (e2) {}
            return 0;
          }
          return this.getInt(cr, name, def);
        };
        var SettingsSecure = Java.use('android.provider.Settings${DOLLAR}Secure');
        var __ssGetInt = SettingsSecure.getInt.overload('android.content.ContentResolver', 'java.lang.String', 'int');
        __ssGetInt.implementation = function (cr, name, def) {
          if (String(name) === 'adb_enabled') {
            try { __ah_rec('EXT_ALGO', 'blockAdb', 'android.provider.Settings${DOLLAR}Secure', 'getInt', [String(name)], '0'); } catch (e2) {}
            return 0;
          }
          return this.getInt(cr, name, def);
        };
        __ah_extDone('blockAdb');
      } catch (e) {
        __ah_extFailHook('blockAdb', e);
      }
    }

    var __ah_extTotal = __ah_extOk + __ah_extFail;
    var __ah_extSummary;
    if (__ah_extTotal === 0) {
      __ah_extSummary = '未启用具体扩展 Hook';
    } else if (__ah_extFail > 0) {
      __ah_extSummary = '成功安装 ' + __ah_extOk + ' 项，失败 ' + __ah_extFail + ' 项：' + __ah_extFailed.join('; ');
    } else {
      __ah_extSummary = '成功安装 ' + __ah_extOk + ' 项';
    }
    var __ah_extAllOk = __ah_extTotal > 0 && __ah_extFail === 0;
    try { send({ type: '__AH_READY', stage: 'extensions', ok: __ah_extAllOk, detail: __ah_extSummary }); } catch (e) {}
    try { send({ type: 'EXT_STATUS', ok: __ah_extAllOk, okCount: __ah_extOk, failCount: __ah_extFail, result: __ah_extSummary }); } catch (e) {}
"""

    private val BLOCKS: List<String> = listOf(
        BLOCK_BASE64, BLOCK_MESSAGEDIGEST, BLOCK_HMAC, BLOCK_CIPHER, BLOCK_TOAST, BLOCK_DIALOG,
        BLOCK_SIGNATURE, BLOCK_CLIPBOARD, BLOCK_EXIT, BLOCK_FILE, BLOCK_VPN, BLOCK_ADB,
    )

    fun generate(extensions: JSONObject?, settings: Settings): String {
        val ext = ExtensionCatalog.normalize(extensions)
        if (!ext.optBoolean("all", false)) return ""
        val wantStack = ext.optJSONObject("recordSettings")?.optBoolean("enableStack", settings.recordStack) ?: settings.recordStack
        val sb = StringBuilder()
        sb.append(HEADER)
        for (block in BLOCKS) sb.append(block)
        sb.append("  });\n")
        sb.append("})();\n")
        return sb.toString()
            .replace("__EXT_JSON__", ext.toString())
            .replace("__WANT_STACK__", if (wantStack) "true" else "false")
    }
}
