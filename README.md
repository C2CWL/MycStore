# MycStore

个人原生 Android 应用管理器，独立实现。Android 8.0+，包名 `com.c2cwl.mycstore`。

首个开发版本支持输入 GitHub 公开仓库网址或 `owner/repo`，查询最新正式版、查看 APK 候选并在本地收藏仓库。查询会向 GitHub 发送仓库路径，不需要账号。设备架构只在本机使用。

- Kotlin + Jetpack Compose Foundation 自绘分组卡片、输入框和按钮，支持深浅色，不引入 Material 3。
- Rust 通过 JNI 解析发布信息，按设备 ABI 和通用包排序。文件名不能证明兼容性或签名，当前不下载或安装 APK。
- GitHub Actions 执行 Rust 单测、NDK 交叉编译及 Android 构建，并检查 Debug APK 包含 arm64-v8a、armeabi-v7a 和 x86_64 三套动态库。构建顺序见 `.github/workflows/android.yml`，Gradle 打包前需先生成 `app/build/rustJni`。

项目代码 © 2026 C2CWL，按 [AGPL-3.0-only](LICENSE) 授权。Gradle Wrapper 等第三方组件保留各自许可。
