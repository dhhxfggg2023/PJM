package com.dhhxfggg.pjm.domain.sandbox

/**
 * 插件脚本开头的 `pjm.*` 便利门面（纯 JS）。
 *
 * native 只暴露唯一通用入口 `pjm.__call(method, argsJson)` 与 `pjm.hostApiVersion`；
 * 这里把文档里的 `pjm.utils.*` / `pjm.cabinet.*` / ... 绑到那一个入口上。
 * 门面不做任何权限或参数判断 —— 路由、权限、额度全部在 Kotlin 的
 * [com.dhhxfggg.pjm.domain.agent.host.HostCapabilityBus] 里；没有能力桥时整段是空操作。
 * 成功时返回该方法的 result 对象；被拒绝/失败时返回 `{ ok: false, error: ... }`。
 */
internal object SandboxHostFacade {
    val SOURCE: String =
        """
(function () {
  if (typeof pjm === 'undefined' || typeof pjm.__call !== 'function') return;
  function merge(base, extra) {
    if (extra) {
      var keys = Object.keys(extra);
      for (var i = 0; i < keys.length; i++) {
        var k = keys[i];
        if (k === '__proto__' || k === 'constructor' || k === 'prototype') continue;
        base[k] = extra[k];
      }
    }
    return base;
  }
  function call(method, args) {
    var r = pjm.__call(method, args === undefined ? {} : args);
    if (r && r.ok === false) return r;
    if (r && r.ok === true && Object.prototype.hasOwnProperty.call(r, 'result')) return r.result;
    return r;
  }
  pjm.call = call;
  pjm.http = {
    requestToHandle: function (url, opts) { return call('http.requestToHandle', merge({ url: url }, opts)); }
  };
  pjm.utils = {
    urlResolve: function (base, rel) { return call('utils.urlResolve', { base: base, rel: rel }); },
    base64Encode: function (text) { return call('utils.base64Encode', { text: text }); },
    base64Decode: function (text) { return call('utils.base64Decode', { text: text }); },
    hash: function (text, algorithm) { return call('utils.hash', { text: text, algorithm: algorithm || 'sha256' }); }
  };
  pjm.html = {
    text: function (html) { return call('html.text', { html: html }); },
    select: function (html, selector) { return call('html.select', { html: html, selector: selector }); },
    selectByRef: function (handleId, selector) { return call('html.selectByRef', { handleId: handleId, selector: selector }); }
  };
  pjm.kv = {
    get: function (key) { return call('kv.get', { key: key }); },
    set: function (key, value) { return call('kv.set', { key: key, value: value }); },
    remove: function (key) { return call('kv.remove', { key: key }); }
  };
  pjm.cabinet = {
    query: function (opts) { return call('cabinet.query', opts || {}); },
    importUrl: function (url, opts) { return call('cabinet.importUrl', merge({ url: url }, opts)); },
    importBatch: function (items) { return call('cabinet.importBatch', { items: items }); },
    importFromHandle: function (handleId, opts) { return call('cabinet.importFromHandle', merge({ handleId: handleId }, opts)); },
    readContent: function (path) { return call('cabinet.read_content', { path: path }); },
    rename: function (path, newName) { return call('cabinet.rename', { path: path, newName: newName }); },
    moveCategory: function (paths, category) { return call('cabinet.moveCategory', { paths: paths, category: category }); },
    setTags: function (paths, tags) { return call('cabinet.setTags', { paths: paths, tags: tags || {} }); },
    trash: function (paths) { return call('cabinet.trash', { paths: paths }); }
  };
  pjm.workspace = {
    list: function (subDir) { return call('workspace.list', { subDir: subDir || '' }); },
    readText: function (relPath) { return call('workspace.readText', { relPath: relPath }); },
    writeText: function (relPath, content) { return call('workspace.writeText', { relPath: relPath, content: content }); },
    delete: function (relPath) { return call('workspace.delete', { relPath: relPath }); },
    exportFromCabinet: function (path, wsRelPath) { return call('workspace.exportFromCabinet', { path: path, wsRelPath: wsRelPath }); },
    importToCabinet: function (wsRelPath, opts) { return call('workspace.importToCabinet', merge({ wsRelPath: wsRelPath }, opts)); }
  };
  pjm.archive = {
    list: function (path) { return call('archive.list', { path: path }); },
    extract: function (path, opts) { return call('archive.extract', merge({ path: path }, opts)); }
  };
  pjm.media = {
    info: function (path) { return call('media.info', { path: path }); },
    convertImage: function (path, opts) { return call('media.convertImage', merge({ path: path }, opts)); }
  };
  pjm.doc = {
    extractText: function (path, opts) { return call('doc.extractText', merge({ path: path }, opts)); }
  };
  pjm.kb = {
    addDoc: function (opts) { return call('kb.addDoc', opts || {}); }
  };
  pjm.ui = {
    emitFile: function (path) { return call('ui.emitFile', { path: path }); },
    progress: function (done, total, message) { return call('ui.progress', { done: done, total: total, message: message }); }
  };
})();

        """.trimIndent()
}
