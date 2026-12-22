(() => {
  if (window.top !== window || !document.documentElement) return;
  // 页面加载时只建立轻量消息入口；完整翻译逻辑只在用户点击“翻译”后导入。
  const port = browser.runtime.connectNative("browser");
  let runtime = null;
  let loading = false;
  const pending = [];
  let diagPromise = null;
  port.onMessage.addListener(message => {
    if (!message || typeof message !== "object") return;
    if (message.type === "diagNetworkTiming" || message.type === "diagMedia") {
      if (!diagPromise) {
        diagPromise = import(browser.runtime.getURL("diag.js")).then(module => module.createDiagRuntime(port));
      }
      diagPromise.then(diag => diag.handleMessage(message)).catch(() => {});
      return;
    }
    if (message.type === "restore" || message.type === "query") {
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
    import(browser.runtime.getURL("translation.js")).then(module => {
      runtime = module.createTranslationRuntime(port);
      while (pending.length) runtime.handleMessage(pending.shift());
    }).catch(() => {
      pending.length = 0;
      try { port.postMessage({ type: "failed", message: "无法加载翻译组件" }); } catch (_) {}
    });
  });
})();
