export function createTranslationRuntime(port) {
  const ignored = "script,style,noscript,textarea,input,select,option,pre,code,svg,canvas,template,iframe,[contenteditable='true'],[aria-hidden='true']";
  const records = new Map();
  const queue = [];
  // 本页内相同文字只请求一次：jobs 是还没翻完的文字，cache 是翻过的（换接口或语言时清空）
  const jobs = new Map();
  const cache = new Map();
  const CACHE_CHARS = 1000000;
  let cacheChars = 0;
  let cacheKey = "";
  // 只翻屏幕内和前后附近的内容：元素进入范围前，它的文字节点在 waiting 里等着
  const waiting = new Map();
  // 已开始观察、还没收到第一次回报的元素；没清空前不能报“完成”
  const unreported = new Set();
  let visibility = null;
  const MAX_IN_FLIGHT = 2;
  const inFlight = new Map();
  // 网页把译文改回原文时最多填回几次，避免和网页脚本来回改个不停
  const MAX_REAPPLY = 3;
  let active = false;
  let engine = "google";
  let target = "zh-CN";
  let observer = null;
  let nextRequestId = 1;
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
    const raw = node.nodeValue || "";
    const known = records.get(node);
    if (known) {
      if (raw === known.translated) return;
      if (raw === known.original) {
        if (known.translated !== null && known.reapplied < MAX_REAPPLY) {
          known.reapplied++;
          node.nodeValue = known.translated;
        }
        return;
      }
    }
    const parent = node.parentNode;
    // 直接挂在 Shadow DOM 根下的文字没有父元素，用宿主元素判断
    const element = node.parentElement || (parent && parent.nodeType === Node.DOCUMENT_FRAGMENT_NODE ? parent.host : null);
    if (!element || isIgnored(element)) return;
    const leading = (raw.match(/^\s*/) || [""])[0];
    const trailing = (raw.match(/\s*$/) || [""])[0];
    const text = raw.slice(leading.length, raw.length - trailing.length);
    if (text.length < 2 || !/\p{L}{2}/u.test(text)) {
      records.delete(node);
      return;
    }
    const record = { original: raw, translated: null, leading, trailing, text, reapplied: 0 };
    records.set(node, record);
    // 翻过的文字直接填，不用等滚到、也不用请求
    if (cache.has(text)) apply(node, record, cache.get(text));
    else watch(element, node);
  }

  function apply(node, record, translation) {
    if (node.nodeValue !== record.original) return;
    record.translated = record.leading + translation + record.trailing;
    if (record.translated !== record.original) node.nodeValue = record.translated;
  }

  function watch(element, node) {
    // display:contents 的元素没有盒子，永远不会“进入屏幕”，改看它的上层
    while (element.parentElement && !element.getClientRects().length &&
      getComputedStyle(element).display === "contents") {
      element = element.parentElement;
    }
    let nodes = waiting.get(element);
    if (!nodes) {
      nodes = new Set();
      waiting.set(element, nodes);
      unreported.add(element);
      // 隐藏的元素也照样观察：以后显示出来并进入范围时会回报
      visibility.observe(element);
    }
    nodes.add(node);
  }

  function onVisibility(entries) {
    if (!active) return;
    for (const entry of entries) {
      const element = entry.target;
      unreported.delete(element);
      if (!entry.isIntersecting) continue;
      const nodes = waiting.get(element);
      if (!nodes) continue;
      waiting.delete(element);
      visibility.unobserve(element);
      for (const node of nodes) enqueue(node);
    }
    pump(); // 整批入队后再组请求
  }

  function enqueue(node) {
    const record = records.get(node);
    if (!record || record.translated !== null || !node.isConnected || node.nodeValue !== record.original) return;
    if (cache.has(record.text)) {
      apply(node, record, cache.get(record.text));
      return;
    }
    let job = jobs.get(record.text);
    if (!job) {
      const parts = splitText(record.text, 1800);
      job = { text: record.text, translations: new Array(parts.length), remaining: parts.length, nodes: new Set() };
      jobs.set(record.text, job);
      parts.forEach((part, index) => queue.push({ job, index, text: part }));
    }
    job.nodes.add(node);
  }

  function remember(text, translation) {
    cache.set(text, translation);
    cacheChars += text.length + translation.length;
    for (const [key, value] of cache) {
      if (cacheChars <= CACHE_CHARS) break;
      cache.delete(key);
      cacheChars -= key.length + value.length;
    }
  }

  const observeOptions = {
    childList: true, subtree: true, characterData: true,
    attributes: true, attributeFilter: ["aria-hidden"]
  };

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

  // 当前范围内的翻完了通知浏览器一次（按钮据此从“翻译中…”变成“显示原文”）
  function notifyIdle() {
    if (idleSent) return;
    idleSent = true;
    try { port.postMessage({ type: "idle" }); } catch (_) {}
  }

  function pump() {
    while (active && queue.length && inFlight.size < MAX_IN_FLIGHT) {
      const items = [];
      let chars = 0;
      while (queue.length && items.length < 16) {
        const item = queue[0];
        if (items.length && chars + item.text.length > 2200) break;
        queue.shift();
        items.push(item);
        chars += item.text.length;
      }
      const id = nextRequestId++;
      inFlight.set(id, items);
      idleSent = false;
      try {
        port.postMessage({ type: "batch", id, engine, target, texts: items.map(item => item.text) });
      } catch (_) {
        fail("翻译通道已断开");
      }
    }
    // 还有节点没扫完、或还没回报是否可见时不能报“完成”
    if (active && !queue.length && !inFlight.size && !unreported.size && scanIndex >= scan.length) notifyIdle();
  }

  function stop() {
    active = false;
    if (observer) observer.disconnect();
    observer = null;
    if (visibility) visibility.disconnect();
    visibility = null;
    waiting.clear();
    unreported.clear();
    jobs.clear();
    queue.length = 0;
    inFlight.clear();
    clearScan();
  }

  function fail(message) {
    stop();
    try { port.postMessage({ type: "failed", message }); } catch (_) {}
  }

  function restore() {
    stop();
    idleSent = false;
    for (const [node, record] of records) {
      if (node.isConnected && record.translated !== null && node.nodeValue === record.translated) {
        node.nodeValue = record.original;
      }
    }
    records.clear();
  }

  function startTranslation(message) {
    restore();
    engine = message.engine === "microsoft" ? "microsoft" : "google";
    target = typeof message.target === "string" ? message.target : "zh-CN";
    if (cacheKey !== engine + "|" + target) {
      cacheKey = engine + "|" + target;
      cache.clear();
      cacheChars = 0;
    }
    active = true;
    // 上下各多留一段：快滚到时就开始翻
    visibility = new IntersectionObserver(onVisibility, { rootMargin: "50% 0px 100% 0px" });
    // 先建观察器，扫描时遇到的 Shadow DOM 要挂到它上面
    observer = new MutationObserver(mutations => {
      if (!active) return;
      for (const mutation of mutations) {
        if (mutation.type === "childList") {
          for (const added of mutation.addedNodes) collectTree(added);
        } else if (mutation.type === "characterData") {
          addTextNode(mutation.target);
        } else if (mutation.target.getAttribute("aria-hidden") !== "true") {
          collectTree(mutation.target);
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
    if (message.type !== "batchResult" || !inFlight.has(message.id)) return;
    const items = inFlight.get(message.id);
    inFlight.delete(message.id);
    if (message.error || !Array.isArray(message.translations) || message.translations.length !== items.length) {
      fail(message.error || "翻译结果不完整");
      return;
    }
    for (let i = 0; i < items.length; i++) {
      const { job, index } = items[i];
      const translated = String(message.translations[i] || "");
      if (!translated) {
        fail("翻译接口返回空结果");
        return;
      }
      job.translations[index] = translated;
      if (--job.remaining) continue;
      const full = job.translations.join("");
      jobs.delete(job.text);
      remember(job.text, full);
      for (const node of job.nodes) {
        const record = records.get(node);
        // 请求途中文字变了的节点跳过，新文字已经按变化事件另行排队
        if (record && record.text === job.text && node.isConnected) apply(node, record, full);
      }
    }
    pump();
  }

  return { handleMessage };
}
