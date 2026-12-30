# ReVenera 私人追更服务

每个实例绑定一台手机。FOSS 使用 HTTPS 同步，可另选 UnifiedPush。私人 FCM 使用独立的数据目录和 Firebase 项目。默认只检查五个固定来源。管理员可以另行启用受信任脚本的作品详情检查。请只向可信局域网或 VPN 开放端口。

## 本机运行

进入 `tools/fcm_relay_go`。构建需要 Go 1.26 或更高版本和 Linux 或 macOS。仓库包含锁版的 go.mod、go.sum 和 vendor/，构建不需要下载 Go 模块。vendor/ 由 go mod vendor 生成，仅清理 goquery 的 .gitignore、regexp2 的 ATTRIB 和 README、goja 的 README 的行尾空白。运行 Linux 静态程序时需要系统 CA 根证书、DNS 和正确的系统时间。

```sh
export GOTOOLCHAIN=local GOPROXY=off GOWORK=off
CGO_ENABLED=0 go build -trimpath -o relay .
export RELAY_DATA="$PWD/data"
export RELAY_LISTEN=:8787
./relay daemon
```

在相同目录的另一终端使用相同环境变量。默认目录为 `./data`。将示例地址换成手机能直连的主机名、IPv4 或不带方括号的 IPv6 地址。端口参数可省略，默认取监听端口，经过端口映射时填外部端口。

```sh
./relay health
./relay invite 192.168.1.20 8787
```

将输出的单行 JSON 粘贴到手机「追更」的自建服务器配对界面，核对地址后再授权来源。邀请码只在终端输出，300 秒内可用一次，新码替换旧码。服务使用自签名证书，邀请内的 `pin` 是叶证书 DER 字节的 SHA-256。不要使用替换证书的 TLS 终止代理。请保护剪贴板、终端输出和持久卷。

- `health` 只测试监听端口的 TCP 连通性。`poll` 单次检查一批到期任务并尝试投递，须先停止 `daemon`。二者通过 `worker.lock` 互斥。
- 清空订阅会删除源令牌、书目及待发事件，保留设备占位。换机或手机遗失时，在服务端执行 `./relay unpair`，随后重新 `invite`。此操作会撤销原 Bearer 和未用邀请码，删除推送端点和设备记录，保留 TLS 身份。仅重新出码无法撤销已有授权。
- `state.json` 含令牌和端点，`identity.pem` 含私钥，均以 0600 创建。目录应为 0700，使用支持 `flock` 和原子重命名的本地文件系统。CLI 与服务共用状态锁，每次提交都同步临时文件、原子替换并同步目录。拉取模式另有独立签名私钥 `vapid.der`（0600），应同这两份文件一起备份和恢复。缺少原身份时服务拒绝启动，以免意外更换客户端已固定的证书。Go 服务兼容客户端协议，首次部署使用新目录，不能直接读取 Python SQLite 卷。

## 来源与检查周期

可在数据目录放置 `sources.json`。FCM 模式从 `RELAY_FCM_DIR` 读取同名文件。可复用原服务的参数文件，只配置已获授权的源，修改后重启。下列字段值为占位符，不要把真实参数提交到仓库。

```json
{
  "api": "<Pica API key>",
  "signature": "<Pica signing key>",
  "copy_manga": {"signature": "<base64>", "umstring": "<client value>"},
  "jm": {"auth": "<guest auth>", "data": "<guest data>", "version": "<version>"}
}
```

| 源 | 同步标识 | 更新判断 |
| --- | --- | --- |
| picacg | 24 位小写十六进制 ID、会话令牌 | 固定详情接口的更新时间，需要 API 参数 |
| copy_manga | 作品路径名、可选令牌 | 优先读公开页日期，仅登录提示或已核实作品缺少日期时使用授权接口。空令牌立即清除旧授权 |
| baihehui | 数字 ID | 公开页更新时间 |
| jm | 正整数 ID | 访客接口返回的最新章节编号和页数，需要 JM 参数 |
| ehentai | `gid/十位小写十六进制识别码` | 公开画廊新版列表中最大的编号 |

上述五源首轮建立基准，以后只认递增版本。仅提供日期的源无法区分同日多次更新。每批交错检查至多 20 本，串行请求间隔 1 秒。正常间隔 30 分钟，失败 5 分钟后重试，429 暂停该源 30 分钟。带令牌的请求遇到 401 时暂停对应来源，需用新会话同步或撤销授权。轮询结果写回前核对书目代次，避免撤权后恢复旧状态。

## 受信任动态源

默认关闭。管理员在中继主机上创建独立的只读目录，设置 `RELAY_TRUSTED_DIR` 为其路径。目录由管理员控制，禁止客户端写入。每个源放置一个 UTF-8 的 `<key>.js`（最大 1 MiB），再把已审查的版本、原始字节的 SHA-256 小写十六进制摘要和完整域名加入同目录的 `manifest.json`（最大 64 KiB）。例如下列脚本对应下文固定版本的包子漫画。

```json
{
  "baozi": {
    "version": "1.1.6",
    "sha256": "6ccb52e7734e54c6dfcfcb9729adb46409f1e5c9d83bbda54313b066013e4255",
    "hosts": ["cn.bzmgcn.com"]
  }
}
```

管理员可按相同规则添加自定义脚本。此实现的信任根是本地清单，不接受远程脚本、下载地址或客户端指定的清单。管理员应从独立可信途径核实原文，再固定摘要。注册和轮询均重新校验，脚本声明的标识与版本须与清单一致。替换脚本或恢复已拒绝的授权时用更高的 revision 重新同步。

- `checker.js` 只向源提供详情检查所需的宿主子集，独立于 `.rvmod`。支持异步 `comic.loadInfo`、默认设置、GET/POST、UTF-8 JSON fetch、HTML/CSS 查询和 Map。需要 WebView、Cloudflare 交互、登录或额外宿主能力时由客户端本机检查。MangaDex 使用完整的日期、章节 ID 和语言标记，比较是否变化。包子漫画比较章节数和末章标签，Komiic 比较章节数和末章 ID。首次或更换脚本/凭据后仅建基线，失败保留上次结果。
- 仅父进程发起 HTTPS 请求。只允许清单列出的精确小写主机名、默认 443 端口，逐跳核验 DNS 全部地址并固定公网 IP 拨号，最多三次重定向。仅向首个主机注入显式授权的 Bearer 与 Cookie，跨域剥离凭据，拒绝跨域重发 POST 正文。每次检查至多 32 个脚本请求，响应压缩前后均限 4 MiB，解压后合计 16 MiB。
- 每本书启一个空环境的 `--sandbox` 子进程。长度前缀帧分别限制脚本输入、请求、响应为 7 MiB、256 KiB、6 MiB。禁用 source maps，不向 JS 暴露宿主文件、环境、进程或直接网络 API。调用深度 256，CPU 3 秒，外层 15 秒强制终止。goja.Interrupt 无法打断原生 Go 函数。SetMemoryLimit 的 80 MiB 是 GC 软目标。本机直启子进程继承操作系统用户权限，未设置独立内存硬限。需要系统级网络和内存隔离时使用下文的独立容器。
- 配置 `RELAY_SANDBOX_SOCKET` 后仅通过私有 Unix 套接字委派检查，连接失败不回退本地。套接字必须仅允许中继和沙箱访问。不要将其挂载到其他应用或转发到公网。

## 推送方式

**UnifiedPush**　在 FOSS 客户端安装并选择 ntfy 或 Sunup 等分发器。拉取实例首次启动或升级时在数据目录原子生成独立的 P-256 签名密钥，重启和解绑均保留。已登记的密钥丢失或不匹配时拒绝启动，须从同一备份还原。旧客户端可忽略配对公钥，旧服务没有公钥时新版客户端仍可注册到不要求 VAPID 的分发器。既有配对若需取得公钥，请重新配对。

投递按 [RFC 8292](https://www.rfc-editor.org/rfc/rfc8292.html) 携带 VAPID，ES256 签名使用 64 字节 R 与 S 拼接，受众为推送端点的源，有效期 10 分钟。签名密钥与 TLS 身份、消息加密临时密钥分离。端点带 `p256dh` 和 `auth` 时按 [RFC 8291](https://www.rfc-editor.org/rfc/rfc8291.html) 发送 `aes128gcm` 单记录消息。无密钥时默认返回 501，客户端继续拉取。只有明确支持明文内容的可信分发器，才可设置 `RELAY_PLAIN_HOST` 为与 URL 完全一致的主机及显式端口部分，如 `push.example.org:8443`。仍强制 HTTPS，分发器能读到通知类型和数量。

登记和每次投递都校验地址。按 [OWASP SSRF 防护建议](https://cheatsheetseries.owasp.org/cheatsheets/Server_Side_Request_Forgery_Prevention_Cheat_Sheet.html) 拒绝含任一非公网地址的解析结果，只拨号已校验的 IP，校验证书主机名，关闭代理和重定向。分发器端点不接受百分号、片段、用户信息及歧义主机。投递失败保留事件 ID，5 分钟后重试，HTTPS 同步仍可读到更新。

**私人 FCM**　设置 `RELAY_FCM_DIR` 指向只读配置目录。放入 `project.json`（仅 `{"project":"your-project-id"}`）与 `sender.pem`（未加密 PKCS#8 或 PKCS#1 RSA 私钥），将读取权限限定为服务用户。项目启用 FCM HTTP v1，服务账号 `revenera-sender@<project>.iam.gserviceaccount.com` 只需 `cloudmessaging.messages.create` 权限，需向此服务账号注册与私钥匹配的 X.509 公钥证书。手机使用同项目的客户端配置，私钥只留服务端。服务通过 RS256 JWT 换取 OAuth2 令牌，使用 [FCM HTTP v1 的 FID](https://firebase.google.com/docs/cloud-messaging/migrate/tokens-to-fids) 投递。更换项目必须切换数据卷。

## HTTP 约定

所有请求都用 HTTPS 和有长度的 JSON 对象，最大 96 KiB。除配对外，需且仅需一个 `Authorization: Bearer <secret>`。鉴权失败返回 403，结构错误返回 400。响应不缓存，服务日志不输出请求、令牌、凭据和上游错误正文。

| 路由 | 请求与结果 |
| --- | --- |
| POST `/v2/pair` | 仅 `code`。返回 `secret` 与 `transport=poll` 及 `vapid`（87 字符无填充 Base64URL 非压缩公钥），私人 FCM 返回 `transport=fcm` 和 `project`。已绑定时有效邀请码也会被消费，返回 409 |
| POST `/v2/capabilities` | `{}` 返回 `builtIns` 五源数组、`sourceRegistrationV1: true` 和布尔值 `dynamicSourcesV1`。仅配置 `RELAY_TRUSTED_DIR` 时后者为 `true`。旧中继缺少 `sourceRegistrationV1` 时客户端不发送空登记。缺基础字段或返回 404/405/501 时，仅保留五源协议 |
| POST `/v2/dynamic-sync` | 独立全量快照 `{registration, revision, entries}`。返回 `revision`、已接受的源键数组 `accepted`、逐源逐书的秒级 `changes` 和逐源 `issues` |
| POST `/v2/sync` | 仅 `registration` 和 `sources`。前者是 22 字符安装 ID 或 FID，后者按源传完整 `{"ids":[],"token":""}` 快照，合计最多 500 本。冲突 409。返回 `active`、`sources`，拉取模式另含 `issues` 与秒级 `changes`。私人 FCM 按需返回五源变化 |
| POST / DELETE `/v2/push-endpoint` | 拉取模式先同步绑定，再用 `registration` 和 `endpoint` 登记或移除。POST 可附一对 Base64URL 编码的 `p256dh`、`auth`。删除只匹配当前地址 |
| POST `/v1/sync` | 旧版哔咔全量快照 `registration`、`ids`、`token`。同一过期令牌返回 409 和 `{"expired":true}` |
| POST `/v1/status` | `{}` 读取汇总状态，不含书目与凭据 |
| POST `/v1/test` | `{}` 发送测试通知。成功 202，无通道或未绑定为 409（`reason=unavailable`），10 秒内重复为 409（`reason=rate_limited`），上游失败 502 |
| POST `/v1/unsubscribe` | `{}` 清除设备和订阅。需要撤销密钥时用本机 `unpair` |

### FOSS 与私人 FCM 的源登记

两种通道使用相同的 v2 全量快照。保留源并发送空书单即可登记，中继不会为它创建轮询任务。`ids` 缺失或为 `null` 时返回 400。要删除源，在对应快照中省略该源。取消订阅或解绑会清除全部登记。

- 内置源在 `/v2/sync` 的 `sources` 中发送 `{"ids":[],"token":""}`，空书单要求令牌为空字符串。旧版 `/v1/sync` 的空书单仍清除哔咔登记。
- 动态源还需协商 `dynamicSourcesV1`。在 `/v2/dynamic-sync` 的 `entries` 中保留 `key`、`version`、`sha256` 并发送 `"ids":[]`。必须省略 `token` 和 `cookie`，即使传空字符串也会返回 400。受信任的空登记计入 `accepted`。
- 未受信任的动态源只保留源键、版本和摘要，不计入 `accepted`。客户端根据 `issues[key] = "source_untrusted"` 回落本机。轮询发现源失去信任时，中继同样只保留这些元数据，清除该源的书目、凭据和待发事件。恢复信任后须用更高的 revision 重新授权。
- `/v1/status` 的 `sources` 列出全部登记。每项 `active` 是书数，待信任项显示 `{"active":0,"issue":"source_untrusted"}`。顶层 `active` 合计内置和动态书数，`registered` 表示设备绑定。`/v2/sync` 只统计内置源。

### 动态快照

动态快照使用同一安装 ID（私人 FCM 传 FID）。revision 为持久化正整数，授权、脚本或书单变化时严格递增。同版本同内容可重试并取得最新状态，旧版本、同版本不同内容或注册冲突返回 409。每项为 `{key,version,sha256,ids,token?,cookie?}`，key 区分大小写，不能与五源重名。除上述空登记外，ids 非空且不重复，每个 ID 最长 150 个 ASCII 字符，限字母、数字、下划线、短横线、波浪线及非首位句点。每张快照最多 500 本。凭据默认省略，须用户按源授权，每项凭据上限 4096 个可打印 ASCII 字符。

动态快照中上传 JS 或指定脚本 URL 会返回 HTTP 400。未获信任的源返回 `source_untrusted`，凭据失效返回 `login`。仅当该源全部订阅书目最近一次检查均失败时才返回 `check_failed`。部分失败时保留该源及已确认更新，失败书目单独重试。动态表与五源表分别同步，`"entries":[]` 清空动态源，`"sources":{}` 清空内置源。离线先保存撤权版本，恢复联网优先补交。服务端保留最近全量版本作为撤权墓碑。`/v1/unsubscribe` 同时清两表并保留版本下界，`unpair` 轮换密钥并重置版本。推送在传输中被撤权时，客户端仍须复核当前授权。

两种推送只传 `kind`、`eventId`、`count`、`signature` 四个字符串。签名使用十六进制解码后的密钥，对前三项用换行连接后的 UTF-8 字节做 HMAC-SHA256，输出小写十六进制。更新和登录提醒 TTL 为 86400 秒，预览为 60 秒。重试复用事件 ID，Android 验签后保留最近 64 个事件 ID 去重。

## Docker 和 systemd

构建镜像需要本地已有构建基础镜像或可访问镜像仓库。运行镜像使用 `scratch`、CA 证书和 UID/GID 65532，挂载独立的 `/data` 卷。宿主机设置 `FOLLOW_PORT` 可调整映射端口。

```sh
docker compose up -d --build
docker compose exec -T follow /relay health
docker compose exec -T follow /relay invite 192.168.1.20 8787
```

Compose 两种模式均由同一镜像启动独立 `sandbox` 服务，UID 65532、只读根、无外部网络，整个沙箱容器的内存及内存加交换额度均为 128 MiB。无需在容器内委托 cgroup。沙箱只与中继共享 `/ipc` 卷，不挂载设备状态、脚本目录或 FCM 密钥。启用动态源时在本机 Compose 覆盖文件中仅给 `follow` 服务的 `volumes` 追加 `/etc/revenera-scripts:/trusted:ro`，并设置环境变量 `RELAY_TRUSTED_DIR=/trusted`。先确认主机目录与清单对 UID 65532 可读。

默认拉取模式下如需加载来源参数，可在本地 Compose 覆盖文件给 `follow` 服务的 `volumes` 追加 `/etc/revenera-follow/sources.json:/data/sources.json:ro`，预先创建权限受限、UID 65532 可读的文件后重新启动。

FCM 模式使用单独的 Compose 项目和端口。确保 UID 65532 可读配置目录及文件。

```sh
export FOLLOW_FCM_DIR=/etc/revenera-follow-fcm FOLLOW_PORT=9443
docker compose -p follow-fcm -f compose.yaml -f compose.fcm.yaml up -d --build
docker compose -p follow-fcm -f compose.yaml -f compose.fcm.yaml exec -T follow /relay invite 192.168.1.20 9443
```

Linux 也可创建同名系统用户和组 `revenera-follow`，将对应架构二进制安装为 `/usr/local/bin/revenera-follow`，将 `revenera-follow.service` 放入 `/etc/systemd/system/`。按需在 `/etc/revenera-follow.env` 设置环境变量，执行 `systemctl daemon-reload` 和 `systemctl enable --now revenera-follow`。CLI 使用同一用户及环境，默认服务示例为 `sudo -u revenera-follow env RELAY_DATA=/var/lib/revenera-follow /usr/local/bin/revenera-follow invite 192.168.1.20`。

## 离线验证与发布

完整原脚本回归用 [venera-app/venera-configs 固定提交](https://github.com/venera-app/venera-configs/tree/a04e05591f7832f7166d6660546613c114d6738a) 的三个文件。原脚本单独取得，不随本仓分发。联网准备一次后可离线运行。测试逐个校验固定摘要，全部请求送至模拟 TLS 上游，未连接漫画网站或真实推送服务。

```sh
mkdir -p build/real
for source in baozi manga_dex komiic; do
  curl -fsSL "https://raw.githubusercontent.com/venera-app/venera-configs/a04e05591f7832f7166d6660546613c114d6738a/$source.js" -o "build/real/$source.js" || exit 1
done
export RELAY_REQUIRE_REAL=1
```

`RELAY_REQUIRE_REAL=1` 使缺少原脚本时测试失败。未设置且没有本地原件时，只跳过对应原件用例，内置离线用例仍覆盖双推送通道。

社区增强的回归测试使用[应用目录](../../core/jsengine/src/main/assets/catalogs/community.json)中的 `baozi.js`、`komiic.js` 和 `manga_dex.js`。下载到 `build/community/` 后运行 `RELAY_REQUIRE_COMMUNITY=1 go test -mod=vendor -run TestRealScriptPolling ./...`。测试用 `scripts_test.go` 中的摘要固定脚本内容，目录更新后须重新审查。

宿主竞态检查需要支持 Go race 的宿主和 C 编译器，Linux 发布关闭 CGO。以下命令在本模块目录运行。

```sh
export GOTOOLCHAIN=local GOPROXY=off GOWORK=off
go vet ./...
CGO_ENABLED=1 go test -race -v ./...
mkdir -p dist
for arch in amd64 arm64; do
  CGO_ENABLED=0 GOOS=linux GOARCH="$arch" go build -trimpath -buildvcs=false \
    -ldflags='-s -w' -o "dist/revenera-follow-linux-$arch" .
done
(cd dist && file revenera-follow-linux-* && shasum -a 256 revenera-follow-linux-* > SHA256SUMS && shasum -a 256 -c SHA256SUMS)
```
