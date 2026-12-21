# R8 规则。GeckoView 的 AAR 自带它需要的保留规则，这里暂时不加额外规则。
# 如果构建时 R8 报 "Missing classes detected"，日志里会给出建议的规则，按报错补充到这里。

# OkHttp / Okio（4.x 自带 consumer 规则，这里只屏蔽可选依赖的告警）
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
