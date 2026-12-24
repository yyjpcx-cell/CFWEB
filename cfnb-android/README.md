# CFNB-Android

Kotlin 原生 Android 版 Cloudflare IP 优选器，最低支持 Android 10（API 29）。

## 当前功能

- 从内置及自定义 URL 拉取节点文本
- 解析 IPv4:port#CC、IPv6 [address]:port#CC 和常见 JSON 节点
- TCP 连通性与延迟测试
- Cloudflare Trace HTTP(S) 响应测试
- 下载测速、抖动计算和综合排序
- 国家代码筛选（留空测试全球节点，例如 HK、JP、US）
- 候选节点数量与并发数可调，并自动保存设置
- 严格检查 Cloudflare Trace / 下载测速 HTTP 状态
- 历史结果保存及 TXT 导出
- 本地执行，不需要自建后端

## 构建

在仓库根目录执行：

```bash
gradle -p cfnb-android assembleDebug
```

APK 输出：`cfnb-android/app/build/outputs/apk/debug/app-debug.apk`

## 上游项目

本项目参考 [xinyitang3/cfnb](https://github.com/xinyitang3/cfnb) 的节点来源、解析和优选流程。原项目许可证请参阅上游仓库。

## 说明

这是首个原生移植版本。测速结果受当前网络、目标节点、运营商路由和 TLS 证书校验影响。后续将继续补齐可用性验证、国家识别、筛选配置和更精细的评分策略。
