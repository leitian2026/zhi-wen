(() => {
  if (window.top !== window || !document.documentElement) return;
  // 只在用户点击展开聊天时由 background.js 注入；同一页面再次注入只重新建立连接。
  if (window.__liveChatReconnect) {
    window.__liveChatReconnect();
    return;
  }
  let port = null;
  let modulePromise = null;

  function connect() {
    if (port) {
      try { port.disconnect(); } catch (_) {}
    }
    const own = browser.runtime.connectNative("browser");
    port = own;
    own.onMessage.addListener(message => {
      if (own !== port || !message || typeof message !== "object" || message.type !== "youtubeChatToggle") return;
      // 聊天面板和 iframe 逻辑在收到命令后才导入
      if (!modulePromise) modulePromise = import(browser.runtime.getURL("youtube_chat.js"));
      modulePromise.then(module => module.toggleYoutubeChat(message, own)).catch(() => {
        try {
          own.postMessage({ type: "youtubeChatResult", success: false, expanded: false, error: "无法加载直播聊天组件" });
        } catch (_) {}
      });
    });
  }

  window.__liveChatReconnect = connect;
  connect();
})();
