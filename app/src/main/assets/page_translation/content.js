(() => {
  if (window.top !== window || !document.documentElement) return;
  // 只在用户点击“翻译”时由 background.js 注入；同一页面再次注入只重新建立连接。
  if (window.__translationReconnect) {
    window.__translationReconnect();
    return;
  }
  let port = null;
  let runtime = null;

  function connect() {
    // App 已经丢掉旧连接：先恢复原文、停止观察，再从头来
    if (runtime) runtime.handleMessage({ type: "restore" });
    runtime = null;
    if (port) {
      try { port.disconnect(); } catch (_) {}
    }
    const own = browser.runtime.connectNative("browser");
    port = own;
    let loading = false;
    const pending = [];
    let diagPromise = null;
    // 浏览器断开连接（扩展停用等）：恢复原文，和按钮状态保持一致
    own.onDisconnect.addListener(() => {
      if (own !== port) return;
      pending.length = 0;
      if (runtime) runtime.handleMessage({ type: "restore" });
    });
    own.onMessage.addListener(message => {
      if (own !== port || !message || typeof message !== "object") return;
      if (message.type === "diagNetworkTiming" || message.type === "diagMedia") {
        if (!diagPromise) {
          diagPromise = import(browser.runtime.getURL("diag.js")).then(module => module.createDiagRuntime(own));
        }
        diagPromise.then(diag => diag.handleMessage(message)).catch(() => {});
        return;
      }
      if (["restore", "close", "retry", "query"].includes(message.type)) {
        if (runtime) runtime.handleMessage(message);
        else if (message.type === "restore") {
          for (let i = pending.length - 1; i >= 0; i--) {
            if (pending[i].type === "translate") pending.splice(i, 1);
          }
        }
        return;
      }
      if (runtime) {
        runtime.handleMessage(message);
        return;
      }
      pending.push(message);
      if (loading) return;
      loading = true;
      // 完整翻译逻辑只在收到翻译命令后导入
      import(browser.runtime.getURL("translation.js")).then(module => {
        if (own !== port) return;
        runtime = module.createTranslationRuntime(own);
        while (pending.length) runtime.handleMessage(pending.shift());
      }).catch(() => {
        pending.length = 0;
        try { own.postMessage({ type: "failed", message: "无法加载翻译组件" }); } catch (_) {}
      });
    });
  }

  window.__translationReconnect = connect;
  connect();
})();
