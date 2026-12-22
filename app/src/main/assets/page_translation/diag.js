// 诊断模式专用：只在浏览器发来诊断请求时才导入，不带任何翻译逻辑。
export function createDiagRuntime(port) {
  // 诊断：只在用户触发直播聊天失败、或切走标签（诊断模式开着）时发一条文字给浏览器，浏览器没开诊断就忽略
  function diag(text) {
    try { port.postMessage({ type: "diag", text: String(text).slice(0, 1500) }); } catch (_) {}
  }

  let mediaWatching = false;
  function reportMedia(label) {
    const v = document.querySelector("video");
    diag(label + "：video=" + (v ? ("paused=" + v.paused + " ended=" + v.ended + " readyState=" + v.readyState) : "无") +
      " document.hidden=" + document.hidden + " visibilityState=" + document.visibilityState);
  }

  // 切走标签时由浏览器请求：立刻报一次状态，并只监听一次 pause / visibilitychange（事件触发，不轮询）
  function diagMedia() {
    reportMedia("切走时");
    if (mediaWatching) return;
    mediaWatching = true;
    const v = document.querySelector("video");
    if (v) v.addEventListener("pause", () => { mediaWatching = false; reportMedia("收到pause事件"); }, { once: true });
    document.addEventListener("visibilitychange", () => reportMedia("收到visibilitychange"), { once: true });
  }

  // 只响应浏览器在诊断模式下发来的请求。使用 Navigation Timing 读取主文档阶段耗时；
  // 资源只输出主机名和阶段耗时，不记录完整 URL 或查询参数。
  function sendNetworkTiming(phase) {
    try {
      const nav = performance.getEntriesByType("navigation")[0];
      if (!nav) {
        port.postMessage({ type: "diagNetwork", phase, summary: "没有 Navigation Timing 记录" });
        return;
      }
      const duration = (end, start) => {
        const value = Number(end) - Number(start);
        return Number.isFinite(value) && value >= 0 ? Math.round(value) : null;
      };
      const fmt = value => value === null ? "不可用" : value + "ms";
      const tcpEnd = nav.secureConnectionStart > 0
        ? nav.secureConnectionStart : nav.connectEnd;
      const dns = duration(nav.domainLookupEnd, nav.domainLookupStart);
      const tcp = duration(tcpEnd, nav.connectStart);
      const tls = nav.secureConnectionStart > 0
        ? duration(nav.connectEnd, nav.secureConnectionStart)
        : null;
      const redirect = nav.redirectEnd > nav.redirectStart
        ? duration(nav.redirectEnd, nav.redirectStart) : 0;
      const ttfb = duration(nav.responseStart, nav.requestStart);
      const download = duration(nav.responseEnd, nav.responseStart);
      const interactive = nav.domInteractive > 0
        ? Math.round(nav.domInteractive) : null;
      const domContentLoaded = nav.domContentLoadedEventEnd > 0
        ? Math.round(nav.domContentLoadedEventEnd) : null;
      const load = nav.loadEventEnd > 0 ? Math.round(nav.loadEventEnd) : null;
      const resources = performance.getEntriesByType("resource")
        .filter(entry => entry.duration >= 300)
        .sort((a, b) => b.duration - a.duration)
        .slice(0, 5)
        .map(entry => {
          let host = "?";
          try { host = new URL(entry.name).host || "?"; } catch (_) {}
          const resourceTcpEnd = entry.secureConnectionStart > 0
            ? entry.secureConnectionStart : entry.connectEnd;
          const resourceTls = entry.secureConnectionStart > 0
            ? duration(entry.connectEnd, entry.secureConnectionStart) : null;
          return host + "/" + entry.initiatorType +
            " total=" + Math.round(entry.duration) + "ms" +
            " dns=" + fmt(duration(entry.domainLookupEnd, entry.domainLookupStart)) +
            " tcp=" + fmt(duration(resourceTcpEnd, entry.connectStart)) +
            " tls=" + fmt(resourceTls) +
            " wait=" + fmt(duration(entry.responseStart, entry.requestStart));
        });
      const summary = [
        "type=" + nav.type,
        "protocol=" + (nav.nextHopProtocol || "?"),
        "redirect=" + fmt(redirect),
        "dns=" + fmt(dns),
        "tcp=" + fmt(tcp),
        "tls=" + fmt(tls),
        "request-to-response=" + fmt(ttfb),
        "download=" + fmt(download),
        "DOM-interactive=" + fmt(interactive),
        "DOMContentLoaded=" + fmt(domContentLoaded),
        "load=" + fmt(load),
        "transfer=" + (Number(nav.transferSize) || 0) + "B",
        "resources>300ms=" + resources.length +
          (resources.length ? " [" + resources.join(" ; ") + "]" : "")
      ].join(" | ");
      port.postMessage({ type: "diagNetwork", phase, summary: summary.slice(0, 1400) });
    } catch (error) {
      try {
        port.postMessage({
          type: "diagNetwork",
          phase,
          summary: "读取网页计时失败：" + String(error).slice(0, 200)
        });
      } catch (_) {}
    }
  }

  function handleMessage(message) {
    if (message.type === "diagNetworkTiming") {
      sendNetworkTiming("document_idle");
      const nav = performance.getEntriesByType("navigation")[0];
      if (nav && nav.loadEventEnd === 0 && document.readyState !== "complete") {
        window.addEventListener("load", () => sendNetworkTiming("window_load"), { once: true });
      }
      return;
    }
    if (message.type === "diagMedia") {
      diagMedia();
      return;
    }
  }

  return { handleMessage };
}
