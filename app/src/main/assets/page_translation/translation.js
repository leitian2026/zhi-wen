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
  // 待检查的文本节点：分批处理，批与批之间让网页响应操作
  const SCAN_SLICE = 200;
  const scan = [];
  let scanIndex = 0;
  let scanHandle = 0;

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

  // closest() 过不了 Shadow DOM 边界，要沿宿主元素逐层往外查
  function isIgnored(element) {
    while (element) {
      if (element.closest(ignored)) return true;
      const root = element.getRootNode();
      element = root.nodeType === Node.DOCUMENT_FRAGMENT_NODE ? root.host : null;
    }
    return false;
  }

  function addTextNode(node) {
    if (!active || !node || node.nodeType !== Node.TEXT_NODE) return;
    const parent = node.parentNode;
    // 直接挂在 Shadow DOM 根下的文字没有父元素，用宿主元素判断
    const element = node.parentElement || (parent && parent.nodeType === Node.DOCUMENT_FRAGMENT_NODE ? parent.host : null);
    if (!element || isIgnored(element) || !element.getClientRects().length) return;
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

  const observeOptions = { childList: true, subtree: true, characterData: true };

  // 组件内部（如 GitHub 的 relative-time）要单独监听，document 的观察器看不到
  function collectShadow(element) {
    const shadow = element.shadowRoot;
    if (!shadow || !observer || element.closest(ignored)) return;
    observer.observe(shadow, observeOptions);
    collectTree(shadow);
  }

  function collectTree(root) {
    if (!active || !root) return;
    if (root.nodeType === Node.TEXT_NODE) {
      addTextNode(root);
      return;
    }
    if (root.nodeType !== Node.ELEMENT_NODE && root.nodeType !== Node.DOCUMENT_FRAGMENT_NODE && root !== document) return;
    if (root.nodeType === Node.ELEMENT_NODE) {
      if (root.closest && root.closest(ignored)) return;
      collectShadow(root);
    }
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT);
    let node;
    // 这里只收集节点（开销小）；样式和布局相关的检查放到分批处理里
    while ((node = walker.nextNode())) {
      if (node.nodeType === Node.TEXT_NODE) scan.push(node);
      else if (node.shadowRoot) collectShadow(node);
    }
    scheduleScan();
  }

  function scheduleScan() {
    if (!active || scanHandle || scanIndex >= scan.length) return;
    // 一次性回调，有节点待处理时才排；timeout 保证忙碌的网页上也能继续
    scanHandle = requestIdleCallback(scanSlice, { timeout: 200 });
  }

  function scanSlice() {
    scanHandle = 0;
    if (!active) return;
    const end = Math.min(scan.length, scanIndex + SCAN_SLICE);
    while (active && scanIndex < end) addTextNode(scan[scanIndex++]);
    if (scanIndex < scan.length) {
      scheduleScan();
      return;
    }
    clearScan();
    pump();
  }

  function clearScan() {
    if (scanHandle) cancelIdleCallback(scanHandle);
    scanHandle = 0;
    scan.length = 0;
    scanIndex = 0;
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
      // 还有节点没扫完时不能报“完成”
      if (scanIndex >= scan.length) notifyIdle();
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
    clearScan();
    inFlight = null;
    try { port.postMessage({ type: "failed", message }); } catch (_) {}
  }

  function restore() {
    active = false;
    idleSent = false;
    if (observer) observer.disconnect();
    observer = null;
    queue.length = 0;
    clearScan();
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
    // 先建观察器，扫描时遇到的 Shadow DOM 要挂到它上面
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
    observer.observe(document.documentElement, observeOptions);
    collectTree(document.body);
    pump(); // 没有可翻译的文字时也要通知“完成”
  }

  function handleMessage(message) {
    if (!message || typeof message !== "object") return;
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
