# MycStore

个人 Android 应用管理器。Android 8.0+ · `com.c2cwl.mycstore` · 版本由 `app/build.gradle.kts` 管理。Kotlin、Compose Foundation 自绘界面、Room、DataStore、WorkManager；Rust 通过 JNI 处理发布数据和 ABI 排序。无 Material 3 依赖。

## 使用

1. **发现**：选择来源，输入仓库路径、网址或包名，也可以扫描二维码填入，确认后才查询。查看候选包和更新日志，可按界面语言在本地英译中或中译英（ML Kit 首次使用需联网下载模型）。
2. **应用**：展开订阅，手动检查、查看版本记录、忽略或恢复当前 tag，选择一个完整 APK。原 `sources/repos` 收藏首次启动迁入 Room，重复迁入不覆盖现有绑定。移除订阅同时清除对应任务、版本与信任记录。
3. **首页**：查看发布线索和任务概览。可批量检查，或按最近一次检查结果批量排队：只处理已绑定、变体唯一匹配、未忽略的候选，跳过已知无需升级的同一文件。
4. **下载**：查看全部、未完成或已校验的任务。可暂停、继续或重试，异常时显示原因。允许通知后，后台下载通知会显示已下载大小与总大小；点「暂停」保留断点，点通知打开下载页。下载后核对实际包名、版本号、变体和签名证书，首次需手动确认信任；随后可调用系统安装器。安装前重新校验，返回时重新读取当前版本，不把打开安装器或用户拒绝算作成功。安装逐个确认。
4. **设置**：主题、语言、通知、周期检查（默认关闭，约每 12 小时，受系统调度和网络限制）、GitHub、Shizuku、备份。桌面长按图标可直达发现或订阅。Android 13+ 需允许通知才能收到提示。

## 来源与限制

- GitHub：`owner/repo` 或仓库 HTTPS 网址。默认最新正式版，也可从最近十条中选择最新公开发布（含预发布）。私有仓库请使用仅目标仓库 Contents 只读的令牌；仅发至 `api.github.com` 首跳，重定向不携带令牌。读取剩余额度及重置时间，限流后退避。
- GitLab.com：支持子组，读取 latest release 的 APK links；Codeberg：从最近 20 条选择符合渠道的发布附件。链接必须使用 HTTPS；跨域重定向受限，部分 CDN 不支持。
- F-Droid：例如 `org.fdroid.fdroid`。读取官方 API 的建议 versionCode，使用标准 `包名_版本号.apk` 文件名，下载后核对两者。非标准命名或拆分包不支持，不等价于验证签名仓库索引。
- JSON：填写不含查询参数和凭据的 HTTPS 清单网址；APK 必须同主机、提供字节数与真实的 64 位十六进制 SHA-256。结构示例（摘要为占位值）：

```json
{"tag":"v1.0","notes":"Changes","files":[{"name":"demo-v1.0.apk","url":"https://example.org/demo-v1.0.apk","size":123456,"sha256":"0000000000000000000000000000000000000000000000000000000000000000"}]}
```

单 APK 上限 1 GiB。需要来源声明大小或可靠的 Content-Length。WorkManager 后台队列同时传输至多两个文件，断网等暂时错误最多自动重试五次；已知长度且有摘要或强 ETag 时尝试 Range，服务器忽略请求、资源变化或分段异常时从头下载。已知大小至少 16 MiB 的 APK，在来源返回匹配的分段响应和强 ETag、空间充足时最多用三段并行下载；服务端不支持则回退单连接。暂停的任务跨应用重启保留，不自动续跑；点继续后，在服务器允许且能验证是同一文件时接着下载，否则安全地重新下载。成功或失败的任务保留七天后在启动或周期检查时清理，也可手动清理。文件名仅用于 ABI 和变体初筛；命名变化无法匹配时需重新订阅、验证绑定。tag 不是升级结论；以 APK 的 Android versionCode 为准。拒绝可见的降级、包名或签名冲突（包括证书轮换）。Android 11+ 看不到包时显示未知。不会上传本机应用清单。

系统安装需授权安装未知应用。Shizuku 为可选方式，需服务运行并单独授权，直接安装按钮会在确认后通过用户服务执行安装，不再弹系统安装确认。请先从独立可信渠道核实签名，来源摘要不是对发布者的背书。

## 数据与备份

GitHub 令牌和 WebDAV 配置使用 Android Keystore AES-GCM 加密，关闭系统自动备份。订阅、发布信息、任务及信任记录保存在应用私有目录。导出 JSON **未加密**，包含私有仓库路径、来源、渠道和忽略项；不导出凭据、证书信任、已下载文件或缓存。恢复预览确认后只添加不存在的订阅，需重新绑定。WebDAV 使用 HTTPS 文件完整地址、Basic 认证或匿名访问；GET 读取，PUT 经确认覆盖，不跟随重定向。不要在来源路径中嵌入密钥。

## 验证

`.github/workflows/android.yml` 在 GitHub Actions 执行 Rust 测试、NDK 三架构交叉构建、JVM / Robolectric 测试、Debug / 未签名 Release 打包以及 arm64-v8a、armeabi-v7a、x86_64 的 JNI 文件检查。Debug 产物不是正式发布。真机验收应覆盖拒绝安装、包可见性、离线及杀进程恢复、私有源限额、WebDAV、Shizuku、相机授权、模型下载和 TalkBack。

## 发布约定

PR 的 `Android / build` 检查测试、两种 APK 的 JNI 打包和 Release 包名、对齐及未签名状态。只有合并后的 `main` push 才上传 `mycstore-unsigned`，内容为一个三架构 `app-release-unsigned.apk`。CI 不持有签名凭据，不创建标签或 GitHub Release。外部统一发版脚本按合并 SHA 取包，单独授权后签名与发布 `MycStore-v<versionName>.apk` 和 `SHA256SUMS`。`X.Y.Z-alpha.N`、`-beta.N`、`-rc.N` 为预发布，转稳定版需明确指定 `X.Y.Z`。

项目代码 © 2026 C2CWL，按 [AGPL-3.0-only](LICENSE) 授权。Gradle Wrapper 等第三方组件保留各自许可。
