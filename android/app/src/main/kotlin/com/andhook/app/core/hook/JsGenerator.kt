package com.andhook.app.core.hook

import com.andhook.app.core.jsQuote
import com.andhook.app.core.model.HookConfig

/**
 * Compiles HookConfig list into a Frida JS script (DESIGN §7).
 * Modes 0-10 map to the templates in §7.2; value tokens go through [ValueSyntax].
 */
object JsGenerator {

    private const val INIT_KEY = "\$init"

    fun generate(configs: List<HookConfig>): String {
        val enabled = configs.filter { it.enable }
        val sb = StringBuilder()
        sb.append("// AndHook generated script — ").append(enabled.size).append(" hook(s)\n")
        sb.append(PROLOGUE).append('\n')
        sb.append("  if (typeof Java === 'undefined') {\n")
        sb.append("    console.log('[AndHook] Java bridge unavailable — enable prelude (frida-java-bridge)');\n")
        sb.append("    try { send({ type: '__AH_READY', stage: 'generated', ok: false, detail: 'Java bridge unavailable — enable prelude' }); } catch (e) {}\n")
        sb.append("    return;\n")
        sb.append("  }\n")
        sb.append("  Java.perform(function () {\n")
        enabled.forEachIndexed { index, cfg ->
            val body = generateHookBody(index, cfg)
            if (body != null) sb.append(body)
        }
        sb.append("    try { send({ type: '__AH_READY', stage: 'generated', ok: __ahFailed === 0, detail: 'hooks installed ' + __ahInstalled + '/' + ")
            .append(enabled.size)
            .append(" + (__ahFailed > 0 ? ' (failed ' + __ahFailed + ')' : '') }); } catch (e) {}\n")
        sb.append("  });\n")
        sb.append("})();\n")
        return sb.toString()
    }

    /** Generates a single hook config as a full standalone script. */
    fun generateOne(config: HookConfig): String = generate(listOf(config))

    private fun generateHookBody(index: Int, c: HookConfig): String? {
        return when (c.mode) {
            0, 1, 2, 5, 6, 7, 9, 10 -> methodHook(index, c)
            3 -> staticField(index, c, record = false)
            4 -> instanceField(index, c, record = false)
            8 -> staticField(index, c, record = true)
            else -> null
        }
    }

    private fun descOf(c: HookConfig): String {
        val base = "${c.className}#${c.methodName}${if (c.params.isNotEmpty()) "(${c.params})" else ""} [mode ${c.mode}]"
        return if (c.desc.isBlank()) base else "${c.desc} — $base"
    }

    private fun methodHook(index: Int, c: HookConfig): String {
        val sb = StringBuilder()
        val cls = if (c.className.isNotBlank()) c.className else c.fieldClassName
        sb.append("    __ah_install(").append(index).append(", ").append(jsQuote(descOf(c))).append(", function () {\n")
        sb.append("      var C = Java.use(").append(jsQuote(cls)).append(");\n")
        sb.append("      __ah_hookOverloads(C, ").append(jsQuote(if (c.methodName == "<init>") INIT_KEY else c.methodName)).append(", ")
            .append(jsQuote(c.params)).append(", function (m, name) {\n")
        sb.append("        var __orig = m.implementation;\n")
        sb.append("        m.implementation = function () {\n")
        sb.append(methodImplementation(c))
        sb.append("        };\n")
        sb.append("      });\n")
        sb.append("    });\n")
        return sb.toString()
    }

    private fun recordCall(c: HookConfig, type: String, resultExpr: String? = null, paramsExpr: String? = null): String {
        val sb = StringBuilder()
        sb.append("          __ah_record({ type: ").append(jsQuote(type))
        sb.append(", className: ").append(jsQuote(if (c.className.isNotBlank()) c.className else c.fieldClassName))
        sb.append(", methodName: name")
        if (c.fieldName.isNotBlank()) sb.append(", fieldName: ").append(jsQuote(c.fieldName))
        if (paramsExpr != null) sb.append(", params: ").append(paramsExpr)
        if (resultExpr != null) sb.append(", result: ").append(resultExpr)
        sb.append(" });\n")
        return sb.toString()
    }

    private fun methodImplementation(c: HookConfig): String {
        val sb = StringBuilder()
        val types = ValueSyntax.splitTypes(c.params)
        when (c.mode) {
            0 -> {
                val v = ValueSyntax.toJs(c.resultValues)
                sb.append("          var __v = ").append(v).append(";\n")
                sb.append(recordCall(c, "HOOK_RESULT", resultExpr = "__ah_repr(__v)"))
                sb.append("          return __v;\n")
            }
            1 -> {
                val slots = ValueSyntax.splitTopLevel(c.resultValues)
                sb.append("          var __args = Array.prototype.slice.call(arguments);\n")
                slots.forEachIndexed { i, raw ->
                    if (raw.isNotBlank()) {
                        val hint = types.getOrElse(i) { "" }
                        sb.append("          __args[").append(i).append("] = ")
                            .append(ValueSyntax.toJs(raw, hint)).append(";\n")
                    }
                }
                sb.append(recordCall(c, "HOOK_PARAM", paramsExpr = "__ah_args(__args)"))
                sb.append("          return __orig.apply(this, __args);\n")
            }
            2 -> {
                sb.append("          var __v = __ah_defaultValue(m.returnType.className);\n")
                sb.append(recordCall(c, "HOOK_RESULT", resultExpr = "__ah_repr(__v)"))
                sb.append("          return __v;\n")
            }
            5 -> {
                sb.append("          var __r = __orig.apply(this, arguments);\n")
                sb.append(recordCall(c, "RECORD_RETURN", resultExpr = "__ah_repr(__r)"))
                sb.append("          return __r;\n")
            }
            6 -> {
                sb.append(recordCall(c, "RECORD_PARAM", paramsExpr = "__ah_args(arguments)"))
                sb.append("          return __orig.apply(this, arguments);\n")
            }
            7 -> {
                sb.append(recordCall(c, "RECORD_PARAM", paramsExpr = "__ah_args(arguments)"))
                sb.append("          var __r = __orig.apply(this, arguments);\n")
                sb.append(recordCall(c, "RECORD_PARAM_RESULT", resultExpr = "__ah_repr(__r)"))
                sb.append("          return __r;\n")
            }
            9 -> {
                sb.append("          var __f = __ah_readField(this, ").append(jsQuote(c.fieldName)).append(");\n")
                sb.append(recordCall(c, "RECORD_FIELD", resultExpr = "__ah_repr(__f)"))
                sb.append("          return __orig.apply(this, arguments);\n")
            }
            10 -> {
                val json = c.resultValues.trim().ifEmpty { "{}" }
                sb.append("          var __json = ").append(json.replace("\n", " ")).append(";\n")
                sb.append("          var __v;\n")
                sb.append("          try {\n")
                sb.append("            var Gson = Java.use('com.google.gson.Gson');\n")
                sb.append("            __v = Gson.\$new().fromJson(JSON.stringify(__json), Java.use(")
                    .append(jsQuote(c.returnClassName)).append(").class);\n")
                sb.append("          } catch (e) {\n")
                sb.append("            __v = __ah_assign(Java.use(").append(jsQuote(c.returnClassName))
                    .append(").\$new(), __json);\n")
                sb.append("          }\n")
                sb.append(recordCall(c, "HOOK_RESULT", resultExpr = "__ah_repr(__v)"))
                sb.append("          return __v;\n")
            }
            else -> sb.append("          return __orig.apply(this, arguments);\n")
        }
        return sb.toString()
    }

    private fun staticField(index: Int, c: HookConfig, record: Boolean): String {
        val sb = StringBuilder()
        val fieldClass = if (c.fieldClassName.isNotBlank()) c.fieldClassName else c.className
        val hasTrigger = c.className.isNotBlank() && c.methodName.isNotBlank() && !record
        sb.append("    __ah_install(").append(index).append(", ").append(jsQuote(descOf(c))).append(", function () {\n")
        if (!hasTrigger) {
            sb.append("      var C = Java.use(").append(jsQuote(fieldClass)).append(");\n")
            if (record) {
                sb.append("      var __f = __ah_readStatic(C, ").append(jsQuote(c.fieldName)).append(");\n")
                sb.append("      __ah_record({ type: 'RECORD_FIELD', className: ").append(jsQuote(fieldClass))
                    .append(", fieldName: ").append(jsQuote(c.fieldName)).append(", result: __ah_repr(__f) });\n")
            } else {
                sb.append("      C[").append(jsQuote(c.fieldName)).append("].value = ")
                    .append(ValueSyntax.toJs(c.resultValues, c.fieldType)).append(";\n")
                sb.append("      __ah_record({ type: 'HOOK_FIELD', className: ").append(jsQuote(fieldClass))
                    .append(", fieldName: ").append(jsQuote(c.fieldName))
                    .append(", result: __ah_repr(__ah_readStatic(C, ").append(jsQuote(c.fieldName)).append(")) });\n")
            }
            sb.append("    });\n")
            return sb.toString()
        }
        if (fieldClass != c.className) {
            sb.append("      var F = Java.use(").append(jsQuote(fieldClass)).append(");\n")
        }
        sb.append("      var C = Java.use(").append(jsQuote(c.className)).append(");\n")
        val holder = if (fieldClass == c.className) "C" else "F"
        sb.append("      __ah_hookOverloads(C, ").append(jsQuote(if (c.methodName == "<init>") INIT_KEY else c.methodName)).append(", ")
            .append(jsQuote(c.params)).append(", function (m, name) {\n")
        sb.append("        var __orig = m.implementation;\n")
        sb.append("        m.implementation = function () {\n")
        val assign = "          $holder[" + jsQuote(c.fieldName) + "].value = " +
            ValueSyntax.toJs(c.resultValues, c.fieldType) + ";\n"
        if (c.hookPoint == "after") {
            sb.append("          var __r = __orig.apply(this, arguments);\n")
            sb.append(assign)
            sb.append("          __ah_record({ type: 'HOOK_FIELD', className: ").append(jsQuote(fieldClass))
                .append(", methodName: name, fieldName: ").append(jsQuote(c.fieldName))
                .append(", result: __ah_repr(__ah_readStatic($holder, ").append(jsQuote(c.fieldName)).append(")) });\n")
            sb.append("          return __r;\n")
        } else {
            sb.append(assign)
            sb.append("          var __r = __orig.apply(this, arguments);\n")
            sb.append("          __ah_record({ type: 'HOOK_FIELD', className: ").append(jsQuote(fieldClass))
                .append(", methodName: name, fieldName: ").append(jsQuote(c.fieldName))
                .append(", result: __ah_repr(__ah_readStatic($holder, ").append(jsQuote(c.fieldName)).append(")) });\n")
            sb.append("          return __r;\n")
        }
        sb.append("        };\n      });\n    });\n")
        return sb.toString()
    }

    private fun instanceField(index: Int, c: HookConfig, record: Boolean): String {
        val sb = StringBuilder()
        sb.append("    __ah_install(").append(index).append(", ").append(jsQuote(descOf(c))).append(", function () {\n")
        sb.append("      var C = Java.use(").append(jsQuote(c.className)).append(");\n")
        sb.append("      __ah_hookOverloads(C, ").append(jsQuote(if (c.methodName == "<init>") INIT_KEY else c.methodName)).append(", ")
            .append(jsQuote(c.params)).append(", function (m, name) {\n")
        sb.append("        var __orig = m.implementation;\n")
        sb.append("        m.implementation = function () {\n")
        val assign = "          this[" + jsQuote(c.fieldName) + "].value = " +
            ValueSyntax.toJs(c.resultValues, c.fieldType) + ";\n"
        if (record || c.hookPoint != "after") {
            sb.append(assign)
            sb.append(recordCall(c, if (record) "RECORD_FIELD" else "HOOK_FIELD",
                resultExpr = "__ah_repr(__ah_readField(this, " + jsQuote(c.fieldName) + "))"))
            sb.append("          var __r = __orig.apply(this, arguments);\n")
            sb.append("          return __r;\n")
        } else {
            sb.append("          var __r = __orig.apply(this, arguments);\n")
            sb.append(assign)
            sb.append(recordCall(c, "HOOK_FIELD",
                resultExpr = "__ah_repr(__ah_readField(this, " + jsQuote(c.fieldName) + "))"))
            sb.append("          return __r;\n")
        }
        sb.append("        };\n      });\n    });\n")
        return sb.toString()
    }

    /** Shared JS runtime helpers; every generated script carries its own copy. */
    val PROLOGUE: String = """
(function () {
  'use strict';
  var __ahCache = {};
  var __ahInstalled = 0;
  var __ahFailed = 0;
  function __ah_emptyList() {
    try { return Java.use('java.util.ArrayList').${'$'}new(); } catch (e) { return []; }
  }
  function __ah_randomString(chars, length, key, updateTime, def) {
    try {
      var now = Date.now();
      var entry = __ahCache[key];
      if (entry && updateTime >= 0 && (now - entry.t) < updateTime * 1000) return entry.v;
      var out = '';
      for (var i = 0; i < length; i++) out += chars.charAt(Math.floor(Math.random() * chars.length));
      __ahCache[key] = { t: now, v: out };
      return out;
    } catch (e) { return def || ''; }
  }
  function __ah_repr(v) {
    try {
      if (v === null) return 'null';
      if (v === undefined) return 'undefined';
      var t = typeof v;
      if (t === 'string' || t === 'number' || t === 'boolean') return String(v);
      if (Array.isArray(v)) return '[' + v.map(function (x) { return __ah_repr(x); }).join(', ') + ']';
      return String(v);
    } catch (e) { return '<unprintable>'; }
  }
  function __ah_args(args) {
    var out = [];
    for (var i = 0; i < args.length; i++) out.push(__ah_repr(args[i]));
    return out;
  }
  function __ah_defaultValue(t) {
    if (t === 'void') return undefined;
    if (t === 'boolean') return false;
    if (t === 'char') return '\u0000';
    if (t === 'int' || t === 'long' || t === 'short' || t === 'byte' || t === 'float' || t === 'double') return 0;
    return null;
  }
  function __ah_record(o) { try { send(o); } catch (e) {} }
  function __ah_readField(obj, name) { try { return obj[name].value; } catch (e) { return '<unreadable>'; } }
  function __ah_readStatic(C, name) { try { return C[name].value; } catch (e) { return '<unreadable>'; } }
  function __ah_assign(obj, data) {
    for (var k in data) {
      if (!Object.prototype.hasOwnProperty.call(data, k)) continue;
      try { obj[k].value = data[k]; } catch (e) {}
    }
    return obj;
  }
  function __ah_install(i, desc, fn) {
    try { fn(); __ahInstalled++; } catch (e) {
      __ahFailed++;
      console.log('[AndHook] hook #' + i + ' failed: ' + e);
      try { send({ type: 'ERROR', subType: 'hook_install', desc: desc, result: String(e) }); } catch (_) {}
    }
  }
  function __ah_hookOverloads(C, methodName, params, installer) {
    var want = null;
    if (params !== '*' && params !== '') {
      want = params.split(',').map(function (s) { return s.trim(); });
    } else if (params === '') {
      want = [];
    }
    function typesOf(ov) {
      var out = [];
      var pts = ov.argumentTypes;
      for (var i = 0; i < pts.length; i++) out.push(pts[i].className);
      return out;
    }
    function match(actual) {
      if (params === '*' || want === null) return true;
      if (want.length !== actual.length) return false;
      for (var i = 0; i < want.length; i++) { if (want[i] !== actual[i]) return false; }
      return true;
    }
    var matched = 0;
    function install(m, name) {
      matched++;
      installer(m, name);
    }
    if (methodName === '*') {
      var jms = C.class.getDeclaredMethods();
      for (var i = 0; i < jms.length; i++) {
        var nm = String(jms[i].getName());
        var holder0 = C[nm];
        if (holder0 === undefined) continue;
        var ovs = holder0.overloads;
        for (var j = 0; j < ovs.length; j++) {
          if (match(typesOf(ovs[j]))) install(ovs[j], nm);
        }
      }
    } else {
      var holder = C[methodName];
      if (holder === undefined) throw new Error('method not found: ' + methodName);
      var list = holder.overloads;
      for (var k = 0; k < list.length; k++) {
        if (match(typesOf(list[k]))) install(list[k], methodName === '${'$'}init' ? '<init>' : methodName);
      }
    }
    if (matched === 0) throw new Error('no matching overload: ' + methodName + '(' + (params || '') + ')');
  }
""".trimIndent()
}