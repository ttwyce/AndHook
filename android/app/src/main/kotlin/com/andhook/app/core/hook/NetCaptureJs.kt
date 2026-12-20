package com.andhook.app.core.hook

/**
 * Built-in network capture script (DESIGN §3.7). Hooks OkHttp's Request/Response builders,
 * HttpURLConnection and URL.openConnection and reports metadata via `send({type:'NET', ...})`.
 * Captured events are routed by RuntimeManager.netSink → HookFacade net store / MCP net_* tools.
 */
object NetCaptureJs {

    fun generate(): String = SCRIPT

    private val SCRIPT = """
// AndHook network capture
(function () {
  if (typeof Java === 'undefined') {
    console.log('[AndHook net] Java bridge unavailable');
    return;
  }
  var __s = function (x) {
    try { return (x === null || x === undefined) ? '' : String(x); } catch (e) { return ''; }
  };
  var __hdr = function (h) {
    try { return h ? String(h.toString()) : ''; } catch (e) { return ''; }
  };
  Java.perform(function () {
    var __net = function (subType, source, method, url, headers, status, body) {
      try {
        send({
          type: 'NET',
          subType: subType,
          source: source,
          method: __s(method),
          url: __s(url),
          headers: __s(headers),
          status: __s(status),
          body: __s(body),
        });
      } catch (e) {}
    };

    // ---- OkHttp Request.Builder.build ----
    try {
      var RequestBuilder = Java.use('okhttp3.Request${'$'}Builder');
      var __rbBuild = RequestBuilder.build.overload();
      __rbBuild.implementation = function () {
        var r = this.build();
        try {
          __net('request', 'okhttp', r.method(), r.url().toString(), __hdr(r.headers()), '', '');
        } catch (e) {}
        return r;
      };
    } catch (e) {
      console.log('[AndHook net] okhttp request hook skipped: ' + e);
    }

    // ---- OkHttp Response.Builder.build ----
    try {
      var ResponseBuilder = Java.use('okhttp3.Response${'$'}Builder');
      var __resBuild = ResponseBuilder.build.overload();
      __resBuild.implementation = function () {
        var r = this.build();
        try {
          var req = r.request();
          var reqMethod = '';
          var reqUrl = '';
          try { reqMethod = req.method(); reqUrl = req.url().toString(); } catch (e2) {}
          __net('response', 'okhttp', reqMethod, reqUrl, __hdr(r.headers()), r.code(), r.message());
        } catch (e) {}
        return r;
      };
    } catch (e) {
      console.log('[AndHook net] okhttp response hook skipped: ' + e);
    }

    // ---- HttpURLConnection ----
    try {
      var HUC = Java.use('java.net.HttpURLConnection');
      var __getCode = HUC.getResponseCode.overload();
      __getCode.implementation = function () {
        var code = this.getResponseCode();
        try {
          __net('response', 'urlconnection', this.getRequestMethod(), this.getURL().toString(), '', code, '');
        } catch (e) {}
        return code;
      };
      var __getIn = HUC.getInputStream.overload();
      __getIn.implementation = function () {
        var s = this.getInputStream();
        try {
          __net('request', 'urlconnection', this.getRequestMethod(), this.getURL().toString(), '', '', '');
        } catch (e) {}
        return s;
      };
    } catch (e) {
      console.log('[AndHook net] urlconnection hook skipped: ' + e);
    }

    // ---- URL.openConnection ----
    try {
      var URLClass = Java.use('java.net.URL');
      var __openConn = URLClass.openConnection.overload();
      __openConn.implementation = function () {
        var c = this.openConnection();
        try {
          __net('open', 'url', '', this.toString(), '', '', '');
        } catch (e) {}
        return c;
      };
    } catch (e) {
      console.log('[AndHook net] url hook skipped: ' + e);
    }
  });
})();
""".trimStart()
}