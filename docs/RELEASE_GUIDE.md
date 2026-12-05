# 知序（ZHIXU）GitHub Release 发布规范

知序应用内更新模块固定从以下 GitHub 仓库拉取最新正式版（不读取 Draft 与 Pre-release）：

- 仓库主页：https://github.com/roninVW/ZHIXU
- Release 页面：https://github.com/roninVW/ZHIXU/releases
- API 地址：`https://api.github.com/repos/roninVW/ZHIXU/releases/latest`

## 每次正式发布步骤

1. **递增版本**：修改 `app/build.gradle.kts` 中的 `appVersionName` 与 `appVersionCode`（`versionCode` 必须严格递增，应用仅以整型 `versionCode` 判断版本新旧，保持 `applicationId = "com.zhixu.app"`）。
2. **构建签名 Release APK**：执行 `./gradlew :app:testDebugUnitTest :app:assembleRelease`，完成对齐与签名后按约定命名为 `ZHIXU-<versionName>.apk`（例如 `ZHIXU-1.1.0.apk`）。
3. **计算 SHA-256（PowerShell 示例）**：
   ```powershell
   $apk = "ZHIXU-1.1.0.apk"
   $sha = (Get-FileHash -Algorithm SHA256 $apk).Hash.ToLower()
   Write-Output $sha
   ```
4. **生成 `zhixu-update.json`**：
   ```json
   {
     "schemaVersion": 1,
     "applicationId": "com.zhixu.app",
     "versionName": "1.1.0",
     "versionCode": 2,
     "minSupportedVersionCode": 2,
     "apkAssetName": "ZHIXU-1.1.0.apk",
     "sha256": "<64位小写SHA256>",
     "forceUpdate": false
   }
   ```
   - `applicationId`：必须与已安装应用包名一致（`com.zhixu.app`）。
   - `apkAssetName`：必须与上传至该 Release 的 APK 附件文件名完全一致。
   - `sha256`：必须与 APK 实际 SHA-256 完全一致，否则应用校验后将删除文件并禁止安装。
   - `minSupportedVersionCode`：低于该值的旧版本会被标记为必须升级。
   - `forceUpdate`：`true` 表示重要/强制更新提示。
5. **创建正式 GitHub Release**：
   - Tag 使用 `v<versionName>`（如 `v1.1.0`），确保为正式版（**不要**勾选 Draft 或 Pre-release）。
   - 在 Release Description 中使用 Markdown 填写与 `CHANGELOG.md` 一致的更新日志（应用内会直接渲染展示）。
   - 上传两个必需附件：`zhixu-update.json` 与 `ZHIXU-<versionName>.apk`。
   - 点击 **Publish release** 即可被知序应用自动识别与安全更新。
