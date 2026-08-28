# gotenberg-preview Agent 约束

## 项目目标

- 本服务接收受信业务后端签发的网盘直链，将 doc/xls 类文档转换为可供 pdf.js 或 iframe 使用的 PDF 流。
- 优先保证安全、缓存正确性和过载保护；不得为了简化实现绕过鉴权、SSRF 检查、格式检测、并发闸门或原子缓存写入。

## 技术与验证

- 使用 Java 17、Vert.x 4 和 Maven；保持异步 `Future` 链路，不在 event loop 上执行阻塞 I/O。
- 不引入 Spring 等并行框架；新增依赖前确认现有 Vert.x/JDK 能否满足。
- 改动后至少运行 `mvn -B clean verify`；涉及容器时再运行 `docker build` 和 `docker compose config`。
- 新增或修复逻辑必须补 `src/test` 下的测试，重点覆盖鉴权、格式检测、SSRF、缓存键和并发边界。

## 架构不变量

- `PdfCache` 和 `ConvertService` 必须由 `Main` 创建为进程级共享实例；不得按 Verticle 重建。
- single-flight 保持 `putIfAbsent(promise.future())` 占位模式；禁止改为可能同步重入的 `computeIfAbsent + onComplete(remove)`。
- `cacheKey` 是业务稳定 ID，回源 `url` 可变；任何会改变 PDF 输出的参数都必须进入 `ConvertOptions.fingerprint()`。
- PDF 写入必须先落临时文件再原子提交；只有确定不可重试的文档/格式错误才能写负缓存。

## 安全与接口

- 禁止提交真实 API Key、HMAC secret、Gotenberg 密码或带签名的生产 URL。
- 保留 HMAC-SHA256 和 `MessageDigest.isEqual` 定长比较；token 校验失败统一返回 403。
- 回源仅允许 HTTP(S)，不得削弱私网、回环、链路本地、CGNAT、ULA 与 IPv4-mapped 地址检查。
- 生产配置应使用 `allowedHosts`；启用 IP 绑定前必须确认入口代理会覆盖 `X-Forwarded-For`。
- 保持 `/api/v1/preview/sign`、`/p/:token`、`/healthz` 及 README 中状态码语义向后兼容。

## 配置、容器与文档

- 新配置必须同时更新 `PreviewConfig`、`Main` 环境变量映射、`config.json` 示例和 README。
- Compose 中 Gotenberg Basic Auth 必须与 preview 的 `PREVIEW_GOTENBERGUSER/PREVIEW_GOTENBERGPASS` 一致。
- Gotenberg 保持内部网络隔离和 `--chromium-disable-routes=true`，除非需求明确要求 Chromium。
- 行为、接口、状态码、环境变量或部署方式变化时同步更新 README。
- Redis 跨节点 single-flight、租户限流和 inode 监控属于架构扩展，未经明确需求不要擅自引入。
