# 冷启动首次打开页面被送回媒体库

2026-10-21。

## 原因

MainActivity 默认从首页启动，底栏在详情或搜索等非主标签页面使用 LastSelectedTabKey 保持上次标签的选中外观。
当上次选择的是媒体库时，冷启动点击首页详情会将底栏的 selectedIndex 从首页同步为媒体库。
底栏淡出期间仍保持组合，因此原 GlassBottomBar 的 LaunchedEffect 会把 currentIndex 写成媒体库。
另一个 snapshotFlow 监听 currentIndex 并调用 onSelected，把这次外部状态同步误当成用户操作。
MainActivity 随即执行 navigateTopLevel，覆盖刚打开的详情或搜索页，退到媒体库。
第一次跳转后底栏本身已经停在媒体库，故同一启动会话中通常不会继续发生同样的首次变化。

## 修正

- 删除“监听选中下标并上报选择”的反馈路径及仅供它使用的 currentIndex。
- 外部 selectedIndex 或紧凑状态变化只驱动指示器动画，不调用导航回调。
- 点击标签保留原回调，拖动结束直接上报用户选中的标签。
- 拖动回调读取最新标签列表，避免同数量的标签重排后按旧顺序跳转。

## 验证

新增 BottomBarNavigationDeviceTest 两项真实组件回归：

1. 打开 playlist/123 后，底栏同步持久化的媒体库选中状态并淡出，导航仍停在详情，且无选择回调。
2. 外部选中标签及紧凑状态变化不产生导航回调。

本地 104 个测试集、674 项 JVM 测试通过，无失败、错误或跳过。Debug 应用与 AndroidTest 测试包编译通过。

新增两项界面回归当前尚未执行：ADB 无设备。正式包构建、关键检查和 APK 签名验证通过。

正式包：`app/build/outputs/apk/release/app-release.apk`，29,931,589 字节，SHA-256 `1817e101c9c28918b763e58f8dac498f823bf9968530512abb292f46749cc981`。最终 ADB 设备列表仍为空，本批没有替换手机现有应用。

构建日志：`temp/startup-navigation-build.log`。
