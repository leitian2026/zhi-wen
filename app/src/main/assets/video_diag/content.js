// 只在诊断模式下启用。全部由页面事件触发，没有定时器和轮询；不记录视频编号和查询参数。
(() => {
  let port = null;
  let left = 150; // 每个网页最多发这么多条，避免反复缓冲时刷掉其他诊断记录

  function send(text) {
    if (left <= 0) return;
    left--;
    try {
      if (!port) {
        const own = browser.runtime.connectNative("browser");
        own.onDisconnect.addListener(() => { if (port === own) port = null; });
        port = own;
      }
      port.postMessage({ text });
    } catch (_) {
      port = null;
    }
  }

  function adState() {
    const player = document.querySelector(".html5-video-player");
    if (!player) return "未知";
    return player.classList.contains("ad-showing") ? "是" : "否";
  }

  function onMedia(event) {
    const v = event.target;
    if (!v || v.tagName !== "VIDEO") return;
    let ahead = 0;
    for (let i = 0; i < v.buffered.length; i++) {
      if (v.buffered.start(i) <= v.currentTime + 0.5 && v.buffered.end(i) > v.currentTime) {
        ahead = v.buffered.end(i) - v.currentTime;
      }
    }
    let text = event.type + " 页面=" + location.pathname.slice(0, 20) + " 广告=" + adState() +
      " 位置=" + v.currentTime.toFixed(1) + "s 已缓冲=" + ahead.toFixed(1) + "s readyState=" + v.readyState +
      " networkState=" + v.networkState + " 分辨率=" + v.videoWidth + "x" + v.videoHeight;
    if (v.getVideoPlaybackQuality) {
      const q = v.getVideoPlaybackQuality();
      text += " 掉帧=" + q.droppedVideoFrames + "/" + q.totalVideoFrames;
    }
    if (v.error) text += " 错误码=" + v.error.code;
    send(text);
  }

  // 媒体事件不冒泡，在捕获阶段监听
  for (const type of ["loadstart", "loadedmetadata", "loadeddata", "canplay", "playing", "waiting", "stalled", "emptied", "error"]) {
    document.addEventListener(type, onMedia, true);
  }

  // 点开视频的时刻，作为计时起点
  document.addEventListener("click", event => {
    const target = event.target;
    if (target && target.closest && target.closest('a[href*="/watch"], a[href*="/shorts/"]')) send("点击视频链接");
  }, true);
})();
