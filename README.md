# gadget-verify

验证手机内置（内嵌）Muse Gadget Python SDK 模拟 Gadget，与同一部手机上的 Muse app 完成同机配对。

- Python 部分直接使用上游 SDK：`meta/muse-gadget-sdk` 的 `linux/src/musegadget`（原样拷贝在 `vendor/muse-gadget-sdk/linux/src/musegadget`，Apache-2.0）。
- `app/src/main/python/verify/sdk_bridge.py` 只负责 Android 状态目录配置和 Chaquopy 类型适配；配对握手、加密、BLE 分帧、provisioning 全部调用上游 `musegadget`（`PairingSession`、`SetupController`、`_verify_and_save`），与 `muse-gadget-everywhere` 的思路一致。
- Kotlin 部分只提供最小 BLE GATT 外设（广播 `MuseGadgetXXXXXX`，GATT 读写/通知）和简单界面。

## 使用

1. 安装 `gadget-verify-debug.apk`（Android 7.0+，需要支持 BLE 外设广播）。
2. 打开 app，可选填 SDK token（`gadgets.muse.ai/settings/sdk-tokens`，不填也能验证配对握手）。
3. 点击“开始配对广播”，界面显示 BLE 名称 `MuseGadgetXXXXXX`。
4. 在同一部手机上打开 Muse app → Settings → Devices → Add Device（先打开 Developer mode 里的 Allow community devices），选择 `MuseGadgetXXXXXX` 完成配对。
5. 界面显示“配对成功”及保存的 `node_id`/账号即验证通过；adb logcat 可看 `python` 和 `GadgetVerify` 日志。

## 构建

GitHub Actions（`.github/workflows/build.yml`）用 JDK 17 + Python 3.11 + Android SDK 35 编译 debug APK，产物在 Actions artifacts `gadget-verify-debug-apk`。

本地构建（需 JDK 17、Android SDK 35、PATH 上有 `python3.11`）：

```sh
./gradlew :app:assembleDebug
```
