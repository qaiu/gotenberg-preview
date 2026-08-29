# gotenberg-preview

Vert.x 4 + Gotenberg 的 doc/xls 在线预览服务。输入网盘直链，输出可直接给 pdf.js 的 PDF。

```
业务后端 ──POST /api/v1/preview/sign (X-Api-Key)──► 拿 token
前端     ──GET  /p/{token}────────────────────────► PDF 流
                    │
                    ├─ 缓存命中 ─────────────────► sendFile（毫秒级）
                    └─ 未命中 → 单飞去重 → 并发闸门 → 回源下载 → 魔数检测
                                                    → gotenberg → 原子落盘
```

## 三个关键设计

### 1. cacheKey 必须是业务稳定 ID，不是 URL

网盘直链带临时签名（`?sign=xxx&t=169...`），**每次都不一样**。如果拿 URL 算缓存 key，
命中率恒为 0，每次预览都重转一遍。

所以 `/sign` 接口把两者拆开：

| 字段 | 用途 | 是否可变 |
|---|---|---|
| `cacheKey` | 算缓存 key | 必须稳定，内容变了才换 |
| `url` | 回源下载 | 随便变，带签名也行 |

建议 `cacheKey` 用 `平台:文件ID:内容hash`，例如 `lanzou:iA1b2C3:9f86d081`。
只有文件内容真的变了才换 key —— 换了 key 等于强制重转。

### 2. 单飞（single-flight）

冷启动时一个热门文件被 100 人同时点开，不做去重就是 100 次 LibreOffice 转换。
`ConvertService.inflight` 把同 key 的并发请求折叠到同一个 Future 上，只转一次。

注意实现里**没有**用 `computeIfAbsent + onComplete(remove)` —— 转换同步失败时
`remove` 会在 `computeIfAbsent` 内部重入，ConcurrentHashMap 直接抛 `Recursive update`。
用的是 `putIfAbsent(promise.future())` 占位。

### 3. 负缓存

损坏文档、密码错、LibreOffice 读不了的文件，gotenberg 返回 400。这类**重试永远失败**，
写 `.fail` 文件缓存 1 小时，避免同一个坏文件反复打转换服务。
500（多为内存压力）不写负缓存，可以重试。

## 权限模型

**两层，职责分开：**

| 层 | 凭证 | 谁持有 | 作用 |
|---|---|---|---|
| 签发 | `X-Api-Key` | 业务后端（服务端到服务端） | 谁能创建预览 |
| 消费 | HMAC token | 浏览器 | 看哪个文件、看到什么时候 |

Token 是无状态的 `base64url(payload).base64url(HMAC-SHA256)`，服务端不存 session。
里面带 `exp`，默认 15 分钟。签名比较用 `MessageDigest.isEqual`（定长，防时序侧信道）。

开 `bindClientIp` 后，token 会绑定签发时业务方传入的 `bindIp`，转发出去也用不了。
代价是移动端切网就失效，按场景取舍。

**注意 XFF**：`clientIp()` 读 `X-Forwarded-For` 第一段。必须确认这个头由你自己的
入口层（Nginx / EdgeOne）覆写，否则客户端可随意伪造，IP 绑定形同虚设。

**SSRF**：回源 URL 由调用方给，等于把出网能力交出去了。`SsrfGuard` 解析域名后
逐个 IP 检查，拦回环 / 私网 / 链路本地 / CGNAT(100.64/10) / ULA / IPv4-mapped。
生产建议再加 `allowedHosts` 白名单。

理论上仍存在 DNS rebinding 窗口（检查和实际连接是两次解析）。要彻底封死，
出网走独立 egress 代理并在网络层限制目标网段。

## 缓存

- 磁盘分片：`{cacheDir}/{key[0:2]}/{key}.pdf`
- 写入先落 `.tmp` 再 `ATOMIC_MOVE`，杜绝读到半截 PDF
- 读命中 touch mtime → 等价 LRU
- 定时扫描（默认 5 分钟）：先删过 TTL 的，再按 mtime 升序删到容量线 85%
- HTTP 层 `ETag` + `Cache-Control: private, max-age=3600, immutable`，命中 `If-None-Match` 回 304

`private` 是故意的：token 在 URL 里，公共 CDN 缓存会串号。
要上 EdgeOne 边缘缓存，就把缓存键配成 `cacheKey`（不含 token），并在边缘做 token 校验。

## 启动

生产推荐两个容器：preview 负责鉴权/回源/缓存，Gotenberg 只做转换。

```bash
export PREVIEW_TOKEN_SECRET=$(openssl rand -hex 32)
export PREVIEW_API_KEYS=$(openssl rand -hex 24)
export GOTENBERG_PASS=$(openssl rand -hex 16)
docker compose up -d --build
```

gotenberg 挂在 `internal: true` 网络上，完全不出网；只有 preview 服务能访问它。
`--chromium-disable-routes=true` 关掉 Chromium 路由，只留 LibreOffice，减少攻击面。
Compose 会把同一组 Basic Auth 凭证同时注入 Gotenberg 和 preview，不能只改其中一侧。

本服务监听 **8080**（可用 `PREVIEW_PORT` 改）。健康检查：`http://localhost:8080/healthz`。

### 单容器（all-in-one）

`latest` 镜像只有 preview，不能单独转换。`*-aio` 把 Gotenberg 和 preview 打进同一个镜像，一条 `docker run` 即可。Gotenberg 只绑在容器内的 `127.0.0.1:3000`，不要映射 3000。建议至少 3–4GB 内存。

国内可用南京大学 GHCR 加速：

```bash
docker run -d --name preview --restart unless-stopped \
  -p 8080:8080 \
  -e PREVIEW_TOKENSECRET=$(openssl rand -hex 32) \
  -e PREVIEW_APIKEYS=$(openssl rand -hex 24) \
  -v preview-cache:/var/cache/preview \
  ghcr.nju.edu.cn/qaiu/gotenberg-preview:latest-aio
```

官方地址把前缀换成 `ghcr.io/qaiu/gotenberg-preview:latest-aio`。单容器里 Gotenberg 与 preview 共享网络，出网能力比 Compose 的 `internal` 网络弱一档，生产仍建议用上面的双容器。

## 配置

`config.json` 适合本地默认值，容器部署建议用环境变量覆盖。列表变量用英文逗号分隔：

| 环境变量 | 默认值 / 说明 |
|---|---|
| `PREVIEW_PORT` | `8080` |
| `PREVIEW_GOTENBERGURL` | `http://127.0.0.1:3000` |
| `PREVIEW_GOTENBERGUSER` / `PREVIEW_GOTENBERGPASS` | Gotenberg Basic Auth，必须同时配置或同时留空 |
| `PREVIEW_CONVERTTIMEOUTMS` / `PREVIEW_CONVERTCONCURRENCY` | `120000` / `4` |
| `PREVIEW_APIKEYS` | 必填，逗号分隔的签发密钥 |
| `PREVIEW_TOKENSECRET` | 必填，至少 32 字符 |
| `PREVIEW_TOKENTTLSEC` / `PREVIEW_BINDCLIENTIP` | `900` / `false` |
| `PREVIEW_MAXSOURCEBYTES` / `PREVIEW_FETCHTIMEOUTMS` | `67108864` / `60000` |
| `PREVIEW_BLOCKPRIVATENETWORK` / `PREVIEW_ALLOWEDHOSTS` | `true` / 空白名单 |
| `PREVIEW_CACHEDIR` / `PREVIEW_CACHEMAXBYTES` | `/var/cache/preview` / `21474836480` |
| `PREVIEW_CACHETTLSEC` / `PREVIEW_CACHESWEEPINTERVALMS` | `604800` / `300000` |
| `PREVIEW_BROWSERCACHESEC` / `PREVIEW_FRAMEANCESTORS` | `3600` / `'self'` |

生产环境建议设置 `PREVIEW_ALLOWEDHOSTS`。布尔值只接受 `true` 或 `false`，错误配置会在启动时直接失败。

## 本地验证

```bash
mvn -B --no-transfer-progress clean verify

export PREVIEW_TOKEN_SECRET=$(openssl rand -hex 32)
export PREVIEW_API_KEYS=$(openssl rand -hex 24)
export GOTENBERG_PASS=$(openssl rand -hex 16)
docker compose config
docker compose up -d --build
curl -fsS http://localhost:8080/healthz
```

## Docker 镜像发布

`.github/workflows/docker-publish.yml` 会先运行 Maven 测试，再构建
`linux/amd64`、`linux/arm64` 镜像：

- Pull Request：只验证，不推送镜像
- 推送 `main`：发布 `latest`、`latest-aio` 和对应的 `sha-<短提交号>` / `sha-<短提交号>-aio`
- 推送 `v*.*.*` 标签：额外发布版本号标签，例如 `v1.2.3`、`1.2.3`、`1.2`，以及 `1.2.3-aio`、`1.2-aio`
- 手动触发：发布当前提交的 `sha-<短提交号>` 和 `sha-<短提交号>-aio`

镜像地址是 `ghcr.io/<owner>/<repository>`，使用仓库自带的 `GITHUB_TOKEN`，无需额外 secret。
部署已发布镜像：

```bash
export PREVIEW_IMAGE=ghcr.io/<owner>/<repository>:v1.2.3
export PREVIEW_TOKEN_SECRET=$(openssl rand -hex 32)
export PREVIEW_API_KEYS=$(openssl rand -hex 24)
export GOTENBERG_PASS=$(openssl rand -hex 16)
docker compose pull preview
docker compose up -d --no-build
```

## 接口

**签发**

```bash
curl -X POST http://localhost:8080/api/v1/preview/sign \
  -H "X-Api-Key: $PREVIEW_API_KEYS" -H 'Content-Type: application/json' \
  -d '{
    "cacheKey": "lanzou:iA1b2C3:9f86d081",
    "url": "https://developer.lanzoug.com/file/xxx.xls?sign=...",
    "filename": "2026年度报表.xls",
    "ttlSec": 900,
    "options": { "singlePageSheets": true }
  }'
# → {"token":"eyJr...","previewPath":"/p/eyJr...","expiresAt":1756...}
```

**预览**

```html
<iframe src="/p/{token}" width="100%" height="900"></iframe>
```

或者交给 pdf.js：`pdfjsLib.getDocument('/p/' + token)`。

## 转换参数

| 参数 | 默认 | 说明 |
|---|---|---|
| `singlePageSheets` | `true` | **xls 必开**。不开的话宽表会按 LibreOffice 默认打印范围切成一堆碎片页 |
| `landscape` | `false` | 横版 |
| `nativePageRanges` | — | `"1-5"`，长文档只转前几页能大幅省时间 |
| `password` | — | 加密文档口令。传错 gotenberg 返回 400，会进负缓存 |

## 状态码

| 码 | 含义 |
|---|---|
| 400 | 请求参数或回源 URL 不合法 |
| 401 | API Key 不对 |
| 403 | token 无效 / 过期 / IP 不匹配 |
| 413 | 源文件超过 `maxSourceBytes` |
| 415 | 魔数不认识的格式 |
| 422 | 文档本身 gotenberg 读不了（已负缓存） |
| 502 | 回源失败或 gotenberg 5xx |
| 503 | 转换队列满 |

## 格式支持

魔数优先，扩展名只用于 CFB 容器内 Word/Excel 消歧。

- OLE2（`D0CF11E0`）→ doc / xls，**金山 WPS 的 `.wps` `.et` 也走这条**（本质就是 doc/xls 换扩展名）
- ZIP（`504B0304`）→ docx / xlsx
- `%PDF` → 直接透传进缓存，不绕 gotenberg
- 其余拒绝

## 待补

- 多实例部署时 single-flight 只在单 JVM 内生效。要跨节点去重，把 `inflight` 换成
  Redis 分布式锁 + 轮询，或者干脆让 LB 按 cacheKey 做一致性哈希
- 缓存目录没做 inode 数量监控，海量小文件场景注意
- 没有按 API Key 的配额/限流，多租户场景要补
