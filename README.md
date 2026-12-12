# W.E. 壁纸工具

Android 本地工具：解析 Wallpaper Engine 的 .pkg / .mpkg 与 project.json，在不联网、不上传任何文件的前提下：

- 场景壁纸渲染导出 MP4（H.264 + AAC，可选帧率/分辨率/循环/音轨，隐藏文字，功能键生效）
- 视频壁纸导出包内现成 MP4（可写入标题/作者/备注、清除 Android 系统标记）
- 图片/未知类型导出原图、包内媒体
- 素材提取：原图 PNG、合成整图 4K、解包文件
- 批量多包处理、导出内容勾选、自定义导出目录（SAF）、本地历史与缩略图
- 界面为深色工业风，支持顶部 edge-to-edge

版本：0.0.1（versionCode 1）

## 说明

- 所有处理均在本机完成，不上传文件；网络仅用于「设置 → 检查更新」查询 GitHub Releases。
- 与 Wallpaper Engine 官方无关联；仅用于处理用户自有的壁纸包。

## 许可证

GPL-3.0（GNU General Public License v3.0），见 [LICENSE](LICENSE)。
