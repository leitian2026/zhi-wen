// 只在扩展启用期间存在。收到 App 的 inject 请求时找到目标标签并注入入口脚本，不监听任何网页事件。
(() => {
  const port = browser.runtime.connectNative("browser");
  port.onMessage.addListener(async message => {
    if (!message || message.type !== "inject") return;
    const result = { type: "injected", id: message.id, success: false };
    try {
      // App 只让目标会话放行 tabs.update（空参数不导航、不切换标签），放行的那个就是目标
      let tabId = null;
      for (const tab of await browser.tabs.query({})) {
        try {
          await browser.tabs.update(tab.id, {});
          tabId = tab.id;
          break;
        } catch (_) {}
      }
      if (tabId !== null) {
        await browser.tabs.executeScript(tabId, { file: "/content.js", runAt: "document_idle" });
        result.success = true;
      }
    } catch (error) {
      result.error = String((error && error.message) || error).slice(0, 200);
    }
    try { port.postMessage(result); } catch (_) {}
  });
})();
