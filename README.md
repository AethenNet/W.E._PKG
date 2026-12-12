# W.E. 壁纸工具

Android 本地工具：解析 Wallpaper Engine 的 `.pkg` / `.mpkg` 与 `project.json`，在不联网、不上传任何文件的前提下：

- 场景壁纸渲染导出 MP4（H.264 + AAC，可选帧率/分辨率/循环/音轨，隐藏文字，功能键生效）
- 视频壁纸导出包内现成 MP4（可写入标题/作者/备注、清除 Android 系统标记）
- 图片/未知类型导出原图、包内媒体
- 素材提取：原图 PNG、合成整图 4K、解包文件
- 批量多包处理、导出内容勾选、自定义导出目录（SAF）、本地历史与缩略图
- 界面为深色工业风（Endfield 风格），支持顶部 edge-to-edge

版本：0.0.1（versionCode 1）

## 构建

依赖：JDK 17、Android build-tools（aapt2 / zipalign / apksigner）、Python 3、curl 或 python urllib。

```bash
# 1) 准备 android.jar（首次构建会自动下载到 tools/android34/android.jar）
#    也可手动下载：https://raw.githubusercontent.com/Sable/android-platforms/master/android-34/android.jar
# 2) 构建
OUT=build ./build.sh app     # APK：build/WEPkgStudio.apk
OUT=build ./build.sh desk    # 桌面预览 harness
```

签名：首次构建会生成 `keystore.jks`（DN: `CN=W.E. Wallpaper Tool, O=W.E., C=CN`）。仓库不包含签名密钥，正式发布 APK 由维护者签名。

## 目录

- `app/` Android 应用源码、资源、字体（Saira，OFL 许可）
- `desk/` 桌面 Java2D 预览与解码/渲染测试
- `tools/` r8.jar 与 pkg 扫描脚本
- `docs/` 格式研究笔记

## 说明

- 所有处理均在本机完成，不上传文件；网络仅用于「设置 → 检查更新」查询 GitHub Releases。
- 与 Wallpaper Engine 官方无关联；仅用于处理用户自有的壁纸包。

## 许可证

GPL-3.0（GNU General Public License v3.0），见 [LICENSE](LICENSE)。
