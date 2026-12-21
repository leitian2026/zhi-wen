(() => {
  if (window.top !== window || !document.documentElement) return;
  // 仅保留轻量消息入口；聊天面板和 iframe 逻辑在用户展开聊天时才导入。
  const port = browser.runtime.connectNative("browser");
  let modulePromise = null;
  port.onMessage.addListener(message => {
    if (!message || typeof message !== "object" || message.type !== "youtubeChatToggle") return;
    if (!modulePromise) modulePromise = import(browser.runtime.getURL("youtube_chat.js"));
    modulePromise.then(module => module.toggleYoutubeChat(message, port)).catch(() => {
      try {
        port.postMessage({ type: "youtubeChatResult", success: false, expanded: false, error: "无法加载直播聊天组件" });
      } catch (_) {}
    });
  });
})();
