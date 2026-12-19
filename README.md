# 多账号浏览器

在同一台手机上同时登录同一网站的多个账号。每个“环境”的 Cookie、本地存储、缓存互相独立，内核是 GeckoView（Firefox）。

## 使用

1. 点右上角“新建环境”，起个名字。
2. 点环境进入浏览，在地址栏输入网址或搜索内容。
3. 长按环境可以重命名或删除。删除会清空该环境里的全部登录状态和网站数据。

## 构建

把整个仓库上传到 GitHub，`.github/workflows/build.yml` 会自动构建。到 Actions 页面打开最新一次运行，在 Artifacts 里下载 `MultiAccountBrowser-v版本号.apk`，安装即可。也可以在 Actions 页面手动运行（Run workflow）。

APK 用仓库里固定的签名，新版本可以直接覆盖安装，环境数据不会丢。

## 要求

- Android 8.0（API 26）及以上，64 位 ARM 设备。
