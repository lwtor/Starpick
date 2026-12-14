# 星匣正式发布

应用 ID 为 com.starpick.app。正式版只允许使用 signing/release-cert.sha256 固定的星匣签名。v0.9.50 及之前的 debug 签名不兼容此正式签名，不能覆盖安装；卸载前先备份或导出数据。

## 配置与校验

从专用私有备份恢复加密的 Starpick PKCS#12 密钥库，口令通过独立的安全凭据管理渠道保存。不要将密钥库、口令或本地签名配置提交到本仓库，也不要用其他应用的密钥。

- 环境方式：STARPICK_RELEASE_KEYSTORE 指向 .p12；STARPICK_RELEASE_PASSWORD_FILE 指向受保护、只含口令的本地文件。
- 本地方式：在不入库的 keystore.properties 中设置 storeFile、storePassword。密钥 alias 固定为 starpick-release。
- 运行 ./gradlew --no-configuration-cache :app:testDebugUnitTest :app:assembleRelease（Windows 用 gradlew.bat）。构建会在出包前核对密钥，在出包后核对实际 APK 签名。

## GitHub Release

版本号取 app/build.gradle.kts 的 appVersion，tag 使用 v<version>。确认包名、版本号和证书后，将正式 APK 附到对应 GitHub Release，并保留固定名 Starpick.apk（用于旧客户端的兼容回退）。可同时附带带版本号的文件，例如 Starpick-v0.9.51-9051.apk。先附上 APK 再发布；不要发布空 Release。
