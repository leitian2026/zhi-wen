export function createTranslationRuntime(port) {
  const ignored = "script,style,noscript,textarea,input,select,option,pre,code,svg,canvas,template,iframe,[contenteditable='true'],[aria-hidden='true']";
  const records = new Map();
  const queue = [];
  let active = false;
  let engine = "google";
  let target = "zh-CN";
  let observer = null;
  let nextRequestId = 1;
  let inFlight = null;
  let idleSent = false;

  function splitText(value, maxLength) {
    const parts = [];
    let start = 0;
    while (start < value.length) {
      let end = Math.min(value.length, start + maxLength);
      if (end < value.length) {
        const boundary = value.lastIndexOf(" ", end);
        if (boundary > start + Math.floor(maxLength * 0.55)) end = boundary + 1;
        if (end > 0) {
          const code = value.charCodeAt(end - 1);
          if (code >= 0xD800 && code <= 0xDBFF) end--;
        }
      }
      if (end <= start) end = Math.min(value.length, start + maxLength);
      parts.push(value.slice(start, end));
      start = end;
    }
    return parts;
  }

  function addTextNode(node) {
    if (!active || !node || node.nodeType !== Node.TEXT_NODE) return;
    const element = node.parentElement;
    if (!element || element.closest(ignored) || !element.getClientRects().length) return;
    const raw = node.nodeValue || "";
    const leading = (raw.match(/^\s*/) || [""])[0];
    const trailing = (raw.match(/\s*$/) || [""])[0];
    const text = raw.slice(leading.length, raw.length - trailing.length);
    if (text.length < 2 || !/\p{L}{2}/u.test(text)) return;

    let record = records.get(node);
    if (record) {
      if (record.queued || (record.translated && raw === record.translated) || raw === record.original) return;
      record.original = raw;
      record.translated = null;
      record.leading = leading;
      record.trailing = trailing;
      record.parts = splitText(text, 1800);
      record.translations = new Array(record.parts.length);
      record.remaining = record.parts.length;
      record.queued = true;
    } else {
      record = {
        original: raw,
        translated: null,
        leading,
        trailing,
        parts: splitText(text, 1800),
        translations: [],
        remaining: 0,
        queued: true
      };
      record.translations = new Array(record.parts.length);
      record.remaining = record.parts.length;
      records.set(node, record);
    }

    for (let i = 0; i < record.parts.length; i++) {
      queue.push({ node, record, index: i, text: record.parts[i] });
    }
    pump();
  }

  function collectTree(root) {
    if (!active || !root) return;
    if (root.nodeType === Node.TEXT_NODE) {
      addTextNode(root);
      return;
    }
    if (root.nodeType !== Node.ELEMENT_NODE && root !== document) return;
    if (root.nodeType === Node.ELEMENT_NODE && root.closest && root.closest(ignored)) return;
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    let node;
    while ((node = walker.nextNode())) addTextNode(node);
  }

  // 队列翻完了通知浏览器一次（翻译栏的按钮据此从“翻译中…”变成“显示原文”）
  function notifyIdle() {
    if (idleSent) return;
    idleSent = true;
    try { port.postMessage({ type: "idle" }); } catch (_) {}
  }

  function pump() {
    if (!active || inFlight) return;
    if (queue.length === 0) {
      notifyIdle();
      return;
    }
    idleSent = false;
    const items = [];
    let chars = 0;
    while (queue.length && items.length < 16) {
      const item = queue[0];
      if (items.length && chars + item.text.length > 2200) break;
      queue.shift();
      items.push(item);
      chars += item.text.length;
    }
    if (!items.length) return;
    const id = nextRequestId++;
    inFlight = { id, items };
    try {
      port.postMessage({ type: "batch", id, engine, target, texts: items.map(item => item.text) });
    } catch (_) {
      inFlight = null;
      fail("翻译通道已断开");
    }
  }

  function fail(message) {
    active = false;
    if (observer) observer.disconnect();
    observer = null;
    queue.length = 0;
    inFlight = null;
    try { port.postMessage({ type: "failed", message }); } catch (_) {}
  }

  function restore() {
    active = false;
    idleSent = false;
    if (observer) observer.disconnect();
    observer = null;
    queue.length = 0;
    inFlight = null;
    for (const [node, record] of records) {
      if (node.isConnected && record.translated && node.nodeValue === record.translated) {
        node.nodeValue = record.original;
      }
    }
    records.clear();
  }

  function startTranslation(message) {
    restore();
    engine = message.engine === "microsoft" ? "microsoft" : "google";
    target = typeof message.target === "string" ? message.target : "zh-CN";
    active = true;
    collectTree(document.body);
    observer = new MutationObserver(mutations => {
      if (!active) return;
      for (const mutation of mutations) {
        if (mutation.type === "childList") {
          for (const added of mutation.addedNodes) collectTree(added);
        } else if (mutation.type === "characterData") {
          addTextNode(mutation.target);
        }
      }
    });
    observer.observe(document.documentElement, { childList: true, subtree: true, characterData: true });
    pump(); // 没有可翻译的文字时也要通知“完成”
  }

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
    if (!message || typeof message !== "object") return;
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
    if (message.type === "translate") {
      try { port.postMessage({ type: "info", lang: document.documentElement.getAttribute("lang") || "" }); } catch (_) {}
      startTranslation(message);
      return;
    }
    if (message.type === "restore") {
      restore();
      return;
    }
    if (message.type === "query") {
      try { port.postMessage({ type: "info", lang: document.documentElement.getAttribute("lang") || "" }); } catch (_) {}
      return;
    }
    if (message.type !== "batchResult" || !inFlight || message.id !== inFlight.id) return;
    const items = inFlight.items;
    inFlight = null;
    if (message.error || !Array.isArray(message.translations) || message.translations.length !== items.length) {
      fail(message.error || "翻译结果不完整");
      return;
    }
    for (let i = 0; i < items.length; i++) {
      const item = items[i];
      const translated = String(message.translations[i] || "");
      if (!translated) {
        fail("翻译接口返回空结果");
        return;
      }
      item.record.translations[item.index] = translated;
      item.record.remaining--;
      if (item.record.remaining === 0) {
        const full = item.record.leading + item.record.translations.join("") + item.record.trailing;
        if (item.node.isConnected && item.node.nodeValue === item.record.original) {
          item.record.translated = full;
          item.node.nodeValue = full;
        }
        item.record.queued = false;
      }
    }
    pump();
  }

  return { handleMessage };
}
