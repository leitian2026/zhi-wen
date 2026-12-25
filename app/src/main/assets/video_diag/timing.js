// 只在诊断模式下启用。页面加载完成后读一次 Navigation Timing 发给浏览器；没有定时器和轮询。
// 只记录主机名和阶段耗时，不记录完整网址和查询参数。
(() => {
  function ms(end, start) {
    const value = end - start;
    return Number.isFinite(value) && value >= 0 ? Math.round(value) + "ms" : "不可用";
  }

  function report() {
    try {
      const nav = performance.getEntriesByType("navigation")[0];
      if (!nav) return;
      const secure = nav.secureConnectionStart > 0;
      const resources = performance.getEntriesByType("resource");
      // 没有 Timing-Allow-Origin 的跨域资源，连接各阶段一律是 0：记为不可用
      const visible = entry => entry.requestStart > 0;
      const opened = entry => visible(entry) && entry.connectEnd > entry.connectStart;
      let openedCount = 0;
      let hiddenCount = 0;
      const byHost = new Map();
      for (const entry of resources) {
        if (!visible(entry)) hiddenCount++;
        if (!opened(entry)) continue;
        openedCount++;
        let host = "?";
        try { host = new URL(entry.name).host || "?"; } catch (_) {}
        byHost.set(host, (byHost.get(host) || 0) + 1);
      }
      const repeated = [...byHost]
        .filter(item => item[1] > 1)
        .sort((a, b) => b[1] - a[1])
        .slice(0, 5)
        .map(item => item[0] + "×" + item[1]);
      const phases = entry => {
        if (!visible(entry)) return "（分段不可用）";
        const secure = entry.secureConnectionStart > 0;
        return "（dns=" + ms(entry.domainLookupEnd, entry.domainLookupStart) +
          " tcp=" + ms(secure ? entry.secureConnectionStart : entry.connectEnd, entry.connectStart) +
          " tls=" + (secure ? ms(entry.connectEnd, entry.secureConnectionStart) : "无") +
          " 等待=" + ms(entry.responseStart, entry.requestStart) + "）";
      };
      const slow = resources
        .filter(entry => entry.duration >= 300)
        .sort((a, b) => b.duration - a.duration)
        .slice(0, 5)
        .map(entry => {
          let host = "?";
          try { host = new URL(entry.name).host || "?"; } catch (_) {}
          return host + "/" + entry.initiatorType + " " + Math.round(entry.duration) + "ms" + phases(entry);
        });
      const text = [
        location.host,
        "type=" + nav.type,
        "protocol=" + (nav.nextHopProtocol || "?"),
        "redirect=" + ms(nav.redirectEnd, nav.redirectStart),
        "dns=" + ms(nav.domainLookupEnd, nav.domainLookupStart),
        "tcp=" + ms(secure ? nav.secureConnectionStart : nav.connectEnd, nav.connectStart),
        "tls=" + (secure ? ms(nav.connectEnd, nav.secureConnectionStart) : "无"),
        "等待响应=" + ms(nav.responseStart, nav.requestStart),
        "下载=" + ms(nav.responseEnd, nav.responseStart),
        "DOM可交互=" + Math.round(nav.domInteractive) + "ms",
        "load=" + Math.round(nav.loadEventEnd || nav.loadEventStart) + "ms",
        "资源=" + resources.length + " 新建连接=" + openedCount + " 不可见=" + hiddenCount,
        "重复建连" + (repeated.length ? "[" + repeated.join(" ; ") + "]" : "无"),
        "慢资源" + (slow.length ? "[" + slow.join(" ; ") + "]" : "无")
      ].join(" | ");
      const port = browser.runtime.connectNative("browser");
      port.postMessage({ kind: "timing", text: text.slice(0, 2000) });
    } catch (_) {}
  }

  const nav = performance.getEntriesByType("navigation")[0];
  if (document.readyState === "complete" && nav && nav.loadEventEnd > 0) report();
  else window.addEventListener("pageshow", report, { once: true });
})();
