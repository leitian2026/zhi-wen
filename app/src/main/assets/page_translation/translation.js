export function createTranslationRuntime(port) {
  const ignored = "script,style,noscript,textarea,input,select,option,pre,code,svg,canvas,template,iframe,[contenteditable='true'],[aria-hidden='true']";
  // 参与组句的行内标签；KEEP 里的内容原样保留
  const INLINE = new Set("A B STRONG EM I U S SPAN SMALL SUB SUP MARK ABBR CITE Q FONT LABEL TIME CODE KBD SAMP VAR BDI BDO DEL INS".split(" "));
  const KEEP = "code,kbd,samp,var,.notranslate,[translate='no']";
  const MAX_RUN_NODES = 60;
  const MAX_RUN_CHARS = 1500;
  const MAX_MARKS = 12;
  const LINKS = /(?:https?:\/\/|www\.)[^\s<>"'，。、（）【】]*[^\s<>"'，。、（）【】.,;:!?)\]]|[\w.+-]+@[\w-]+(?:\.[\w-]+)+/g;
  // 记录超过这个数就清一次已经从网页移除的节点
  const SWEEP_STEP = 2000;
  let sweepAt = SWEEP_STEP;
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
  // 浏览器给每轮翻译的编号，回报时带上，旧一轮的消息会被丢掉
  let gen = 0;
  // 有请求失败后暂停发新请求，等用户点重试
  let halted = false;
  // 本轮扫描里已经查过缓存没命中的节点，避免同一段反复匹配
  const missed = new Set();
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
      // 网页标记的“不要翻译”；整页级别（html / body）的标记不理会，因为是用户主动要求翻译
      const marked = element.closest(".notranslate,[translate='no']");
      if (marked && marked !== document.body && marked !== document.documentElement) return true;
      const root = element.getRootNode();
      element = root.nodeType === Node.DOCUMENT_FRAGMENT_NODE ? root.host : null;
    }
    return false;
  }

  function elementOf(node) {
    const parent = node.parentNode;
    // 直接挂在 Shadow DOM 根下的文字没有父元素，用宿主元素判断
    return node.parentElement || (parent && parent.nodeType === Node.DOCUMENT_FRAGMENT_NODE ? parent.host : null);
  }

  function blockOf(element) {
    while (element.parentElement && INLINE.has(element.tagName)) element = element.parentElement;
    return element;
  }

  // 找出和这个节点连在一起的一串行内文字；太长或结构复杂时返回 null，按单个节点翻
  function runOf(node) {
    const block = blockOf(elementOf(node));
    let run = [];
    let found = null;
    let count = 0;
    const close = () => {
      if (run.includes(node)) found = run;
      run = [];
    };
    const visit = parent => {
      for (const child of parent.childNodes) {
        if (found || count > MAX_RUN_NODES) return;
        if (child.nodeType === Node.TEXT_NODE) {
          count++;
          run.push(child);
        } else if (child.nodeType === Node.ELEMENT_NODE) {
          const tag = child.tagName.toUpperCase();
          if (tag === "IMG" || tag === "SVG") continue;
          if (INLINE.has(tag) && !child.shadowRoot) visit(child);
          else close();
        }
      }
    };
    visit(block);
    close();
    return count > MAX_RUN_NODES ? null : found;
  }

  function hasWords(text) {
    return /\p{L}{2}/u.test(text.replace(LINKS, " "));
  }

  // 已经是目标语言的文字不再请求（只判断中、日、韩，拉丁字母语言认不准）
  function alreadyTarget(text, element) {
    const letters = text.match(/\p{L}/gu);
    if (!letters) return false;
    const tagged = element.closest("[lang]");
    const lang = (tagged ? tagged.getAttribute("lang") : "").toLowerCase();
    const share = pattern => (text.match(pattern) || []).length / letters.length;
    if (target === "ja") return share(/[\p{sc=Hiragana}\p{sc=Katakana}]/gu) > 0.2;
    if (target === "ko") return share(/\p{sc=Hangul}/gu) > 0.5;
    if (!target.startsWith("zh")) return false;
    if (lang.startsWith("ja") || /[\p{sc=Hiragana}\p{sc=Katakana}\p{sc=Hangul}]/u.test(text)) return false;
    const traditional = /hant|-tw|-hk|-mo/.test(lang);
    const wantTraditional = target === "zh-TW";
    if (lang.startsWith("zh") && traditional !== wantTraditional) return false;
    if (!lang.startsWith("zh") && wantTraditional) return false;
    return share(/\p{sc=Han}/gu) > 0.6;
  }

  // 网址和邮箱换成占位符；接口弄丢或弄重了占位符就返回 null
  function protect(text) {
    const saved = [];
    const source = text.replace(LINKS, match => "{{" + (saved.push(match) - 1) + "}}");
    const recover = translated => {
      const seen = new Set();
      let valid = true;
      const result = translated.replace(/[{｛]{2}\s*(\d+)\s*[}｝]{2}/g, (all, index) => {
        if (saved[index] === undefined || seen.has(index)) valid = false;
        seen.add(index);
        return saved[index];
      });
      return valid && seen.size === saved.length ? result : null;
    };
    return { source, recover };
  }

  function edges(raw) {
    const leading = raw.match(/^\s*/)[0];
    const trailing = raw.slice(leading.length).match(/\s*$/)[0];
    return { leading, trailing, core: raw.slice(leading.length, raw.length - trailing.length) };
  }

  function makeUnit(nodes, source, render) {
    return {
      nodes, source, render,
      originals: nodes.map(node => node.nodeValue),
      owners: nodes.map(node => records.get(node))
    };
  }

  function singleUnit(node) {
    const { leading, trailing, core } = edges(node.nodeValue);
    const guard = protect(core);
    return makeUnit([node], guard.source, translated => {
      const text = guard.recover(translated);
      return [text === null ? node.nodeValue : leading + text + trailing];
    });
  }

  // 整句送翻：行内标签里的文字用 [[n]]…[[/n]] 标出来，译文按标记分回原来的节点
  function groupUnit(node) {
    const run = runOf(node);
    if (!run) return null;
    const block = blockOf(elementOf(node));
    const pieces = [];
    let source = "";
    let marks = 0;
    let prose = false;
    for (const child of run) {
      const raw = child.nodeValue || "";
      const { core } = edges(raw);
      if (!core) {
        source += raw ? " " : "";
        continue;
      }
      const element = elementOf(child);
      const keep = !!element.closest(KEEP) && element.closest(KEEP) !== document.body && element.closest(KEEP) !== document.documentElement;
      if (!keep && isIgnored(element)) return null;
      const record = records.get(child);
      // 已经翻过或正在翻的节点不再并进整句
      if (record && (record.pending || record.translated !== null)) return null;
      const piece = { node: child, keep, mark: element === block && !keep ? -1 : marks++, guard: protect(core) };
      if (!keep && !element.closest("a,button") && hasWords(core)) prose = true;
      const body = piece.guard.source;
      const lead = /^\s/.test(raw) ? " " : "";
      const tail = /\s$/.test(raw) ? " " : "";
      source += lead + (piece.mark < 0 ? body : "[[" + piece.mark + "]]" + body + "[[/" + piece.mark + "]]") + tail;
      pieces.push(piece);
    }
    source = source.replace(/\s+/g, " ").trim();
    // 一排链接（导航菜单）不算句子
    if (!prose || pieces.length < 2 || marks > MAX_MARKS || source.length > MAX_RUN_CHARS) return null;
    for (const piece of pieces) {
      if (!records.has(piece.node)) records.set(piece.node, { original: piece.node.nodeValue, translated: null, reapplied: 0 });
    }
    return makeUnit(pieces.map(piece => piece.node), source, translated => split(translated, pieces));
  }

  // 标记必须一个不少、顺序不变（不移动网页节点），否则返回 null 改为逐段翻
  function split(translated, pieces) {
    const tokens = translated.split(/[\[【［]{2}\s*([\/／]?)\s*(\d+)\s*[\]】］]{2}/);
    const marked = pieces.filter(piece => piece.mark >= 0);
    if (tokens.length !== marked.length * 6 + 1) return null;
    const values = new Map();
    const append = (piece, text) => values.set(piece, (values.get(piece) || "") + text);
    let carry = "";
    let at = 0;
    // 两个标记之间的文字给原来位于那里的纯文字节点；没有就并到相邻节点
    const gap = (text, until) => {
      const plain = [];
      while (at < pieces.length && pieces[at] !== until) plain.push(pieces[at++]);
      if (plain.length) {
        append(plain[0], carry + text);
        plain.slice(1).forEach(piece => append(piece, ""));
        carry = "";
      } else {
        carry += text;
      }
    };
    for (let k = 0; k < marked.length; k++) {
      const i = k * 6;
      const piece = marked[k];
      if (tokens[i + 1] || !tokens[i + 4] || +tokens[i + 2] !== piece.mark || +tokens[i + 5] !== piece.mark) return null;
      gap(tokens[i], piece);
      append(piece, carry + tokens[i + 3]);
      carry = "";
      at++;
    }
    gap(tokens[marked.length * 6], null);
    if (carry) append(pieces[pieces.length - 1], carry);
    // 词与词之间的空格以译文为准；中日文和标点旁边的空格去掉
    const cjk = "[\\p{sc=Han}\\p{sc=Hiragana}\\p{sc=Katakana}，。！？：；、（）]";
    const startsCjk = new RegExp("^\\s*" + cjk, "u");
    const endsCjk = new RegExp(cjk + "\\s*$", "u");
    const result = [];
    for (let i = 0; i < pieces.length; i++) {
      const piece = pieces[i];
      const raw = piece.node.nodeValue;
      if (piece.keep) {
        result.push(raw);
        continue;
      }
      let text = piece.guard.recover(values.get(piece) || "");
      if (text === null) return null;
      if (startsCjk.test(text)) text = text.trimStart();
      if (endsCjk.test(text)) text = text.trimEnd();
      // 整句首尾原有的空白补回去
      const { leading, trailing } = edges(raw);
      if (i === 0 && text) text = leading + text.trimStart();
      if (i === pieces.length - 1 && text) text = text.trimEnd() + trailing;
      result.push(text);
    }
    return result;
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
    const element = elementOf(node);
    if (!element || isIgnored(element)) return;
    const text = edges(raw).core;
    if (text.length < 2 || !hasWords(text) || alreadyTarget(text, element)) {
      records.delete(node);
      return;
    }
    records.delete(node);
    // 翻过的内容直接填，不用等滚到、也不用请求；记录只在这里和快进入屏幕时才建
    if (cache.size && !missed.has(node)) {
      records.set(node, { original: raw, translated: null, reapplied: 0 });
      const unit = groupUnit(node) || singleUnit(node);
      if (cache.has(unit.source) && apply(unit, cache.get(unit.source))) return;
      for (const other of unit.nodes) missed.add(other);
      records.delete(node);
    }
    watch(blockOf(element), node);
  }

  function sweep() {
    for (const node of records.keys()) if (!node.isConnected) records.delete(node);
    for (const element of waiting.keys()) {
      if (element.isConnected) continue;
      visibility.unobserve(element);
      waiting.delete(element);
      unreported.delete(element);
    }
    sweepAt = records.size + waiting.size + SWEEP_STEP;
  }

  // 请求途中任何节点变了就整组放弃，返回 false
  function apply(unit, translation) {
    const stale = unit.nodes.some((node, i) =>
      !node.isConnected || node.nodeValue !== unit.originals[i] || records.get(node) !== unit.owners[i]);
    if (stale) return false;
    const values = unit.render(translation);
    if (!values) return false;
    unit.nodes.forEach((node, i) => {
      const record = unit.owners[i];
      record.pending = false;
      record.translated = values[i];
      if (values[i] !== record.original) node.nodeValue = values[i];
    });
    return true;
  }

  // 整组没填成：还是原文的节点重新处理；标记对不上的改为逐个翻
  function retry(unit, solo) {
    unit.nodes.forEach((node, i) => {
      const record = records.get(node);
      if (!record || record !== unit.owners[i]) return;
      record.pending = false;
      if (solo) record.solo = true;
      if (node.isConnected && node.nodeValue === record.original && hasWords(record.original)) enqueue(node);
    });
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
    if (records.size + waiting.size >= sweepAt) sweep();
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
    if (!node.isConnected) return;
    const element = elementOf(node);
    if (!element) return;
    let record = records.get(node);
    if (!record) {
      const raw = node.nodeValue || "";
      const text = edges(raw).core;
      if (text.length < 2 || !hasWords(text) || isIgnored(element) || alreadyTarget(text, element)) return;
      record = { original: raw, translated: null, reapplied: 0 };
      records.set(node, record);
    }
    if (record.pending || record.translated !== null || node.nodeValue !== record.original) return;
    const unit = (!record.solo && groupUnit(node)) || singleUnit(node);
    if (cache.has(unit.source)) {
      if (!apply(unit, cache.get(unit.source))) retry(unit, true);
      return;
    }
    unit.owners.forEach(owner => { owner.pending = true; });
    let job = jobs.get(unit.source);
    if (!job) {
      const parts = splitText(unit.source, 1800);
      job = { text: unit.source, translations: new Array(parts.length), remaining: parts.length, units: [] };
      jobs.set(unit.source, job);
      parts.forEach((part, index) => queue.push({ job, index, text: part }));
    }
    job.units.push(unit);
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
    missed.clear();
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
  function post(data) {
    try { port.postMessage({ ...data, gen }); } catch (_) {}
  }

  // 失败的部分放回队首，已经翻好的保留
  function halt(items, message) {
    queue.unshift(...items);
    if (halted) return;
    halted = true;
    idleSent = false;
    post({ type: "partial", message });
  }

  function notifyIdle() {
    if (idleSent) return;
    idleSent = true;
    try { post({ type: "idle" }); } catch (_) {}
  }

  function pump() {
    while (active && !halted && queue.length && inFlight.size < MAX_IN_FLIGHT) {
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
        port.postMessage({ type: "batch", gen, id, engine, target, texts: items.map(item => item.text) });
      } catch (_) {
        fail("翻译通道已断开");
      }
    }
    // 还有节点没扫完、或还没回报是否可见时不能报“完成”
    if (active && !halted && !queue.length && !inFlight.size && !unreported.size && scanIndex >= scan.length) notifyIdle();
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
    missed.clear();
    halted = false;
    clearScan();
  }

  function fail(message) {
    stop();
    post({ type: "failed", message });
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
    sweepAt = SWEEP_STEP;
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
    gen = message.gen | 0;
    // 上下各多留一段：快滚到时就开始翻
    visibility = new IntersectionObserver(onVisibility, { rootMargin: "50% 0px 100% 0px" });
    // 先建观察器，扫描时遇到的 Shadow DOM 要挂到它上面
    observer = new MutationObserver(mutations => {
      if (!active) return;
      missed.clear();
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
    if (message.type === "restore" || message.type === "close") {
      restore();
      if (message.type === "close") {
        cache.clear();
        cacheChars = 0;
      }
      return;
    }
    if (message.type === "retry") {
      if (!active) return;
      halted = false;
      idleSent = false;
      pump();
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
      halt(items, message.error || "翻译结果不完整");
      return;
    }
    for (let i = 0; i < items.length; i++) {
      const { job, index } = items[i];
      const translated = String(message.translations[i] || "");
      if (!translated) {
        halt(items.slice(i), "翻译接口返回空结果");
        return;
      }
      job.translations[index] = translated;
      if (--job.remaining) continue;
      const full = job.translations.join("");
      jobs.delete(job.text);
      remember(job.text, full);
      for (const unit of job.units) {
        if (!apply(unit, full)) retry(unit, unit.render(full) === null);
      }
    }
    pump();
  }

  return { handleMessage };
}
