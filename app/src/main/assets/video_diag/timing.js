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
      const slow = performance.getEntriesByType("resource")
        .filter(entry => entry.duration >= 300)
        .sort((a, b) => b.duration - a.duration)
        .slice(0, 5)
        .map(entry => {
          let host = "?";
          try { host = new URL(entry.name).host || "?"; } catch (_) {}
          return host + "/" + entry.initiatorType + " " + Math.round(entry.duration) + "ms";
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
        "慢资源" + (slow.length ? "[" + slow.join(" ; ") + "]" : "无")
      ].join(" | ");
      const port = browser.runtime.connectNative("browser");
      port.postMessage({ kind: "timing", text: text.slice(0, 1400) });
    } catch (_) {}
  }

  const nav = performance.getEntriesByType("navigation")[0];
  if (document.readyState === "complete" && nav && nav.loadEventEnd > 0) report();
  else window.addEventListener("pageshow", report, { once: true });
})();
