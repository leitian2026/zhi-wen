(() => {
  if (window.top !== window || !document.documentElement) return;
  const port = browser.runtime.connectNative("browser");
  function toggleYoutubeChat(message) {
    const videoId = typeof message.videoId === "string" ? message.videoId : "";
    const expanded = message.expanded === true;
    const panelId = "__browser_youtube_live_chat";
    const existing = document.getElementById(panelId);
    if (!expanded) {
      if (existing) existing.remove();
      port.postMessage({ type: "youtubeChatResult", success: true, expanded: false });
      return;
    }
    if (!/^[A-Za-z0-9_-]{6,}$/.test(videoId)) {
      port.postMessage({ type: "youtubeChatResult", success: false, expanded: false, error: "无法识别直播视频地址" });
      return;
    }
    if (existing) { port.postMessage({ type: "youtubeChatResult", success: true, expanded: true }); return; }
    const player = document.querySelector("#player-container-outer, #player-container, #player-container-id, ytm-player, ytd-player");
    if (!player || !player.parentElement) {
      port.postMessage({ type: "youtubeChatResult", success: false, expanded: false, error: "找不到直播播放器，请等页面加载完成后重试" });
      return;
    }
    const panel = document.createElement("section");
    panel.id = panelId;
    panel.setAttribute("aria-label", "直播实时聊天");
    panel.style.cssText = "display:block;position:relative;box-sizing:border-box;width:100%;clear:both;margin:12px 0;padding:0;overflow:hidden;background:#fff;border:1px solid #dadce0;border-radius:10px";
    const heading = document.createElement("div");
    heading.style.cssText = "height:40px;display:flex;align-items:center;justify-content:space-between;padding:0 12px;box-sizing:border-box;font:500 14px sans-serif;color:#202124;background:#f8f9fa";
    const label = document.createElement("span");
    label.textContent = "直播实时聊天";
    const close = document.createElement("button");
    close.type = "button";
    close.textContent = "收起";
    close.setAttribute("aria-label", "收起直播实时聊天");
    close.style.cssText = "border:0;background:transparent;color:#1a73e8;font:500 14px sans-serif;padding:8px;cursor:pointer";
    close.addEventListener("click", () => {
      panel.remove();
      try { port.postMessage({ type: "youtubeChatResult", success: true, expanded: false }); } catch (_) {}
    });
    heading.append(label, close);
    const frame = document.createElement("iframe");
    const chatUrl = new URL("https://www.youtube.com/live_chat");
    chatUrl.searchParams.set("v", videoId);
    chatUrl.searchParams.set("embed_domain", location.hostname);
    frame.src = chatUrl.toString();
    frame.title = "YouTube 直播实时聊天";
    frame.setAttribute("allow", "autoplay; encrypted-media; picture-in-picture");
    frame.setAttribute("allowfullscreen", "");
    frame.style.cssText = "display:block;width:100%;height:420px;max-height:65vh;min-height:300px;border:0;background:#fff";
    panel.append(heading, frame);
    const insertionPoint = player.closest("#player-container-outer, #player-container, #player-container-id") || player;
    const below = document.querySelector(".watch-below-the-player");
    if (below) below.insertAdjacentElement("afterbegin", panel);
    else insertionPoint.insertAdjacentElement("afterend", panel);
    port.postMessage({ type: "youtubeChatResult", success: true, expanded: true });
  }
  port.onMessage.addListener(message => {
    if (message && typeof message === "object" && message.type === "youtubeChatToggle") toggleYoutubeChat(message);
  });
})();
