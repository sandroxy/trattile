# Trattile

[English](README-EN.md) · [开发与验证](DEVELOPMENT.md)

Trattile 为 Android 和 iOS 提供原生手写画布。可以在空白页书写、绘图或签名，也可以在图片、文档或幻灯片上放置透明批注层。宿主决定页面归属、背景、存储和业务确认流程。

## 从源码接入

当前为开发版本。Android 工程配置最低 API 23，使用 SDK 36 编译。iOS 工程配置最低 iOS 15。最低版本声明不代表已在对应设备上验收。

Android 在宿主的 settings.gradle 加入 `includeBuild("../trattile/native/android")`，配置 Google Maven 与 Maven Central，在应用模块加入 `implementation("io.github.sandroxy:trattile:0.1.0")`。使用 Kotlin 并导入 `com.sandrox.trattile.*`。

```kotlin
val page = InkPage("slides/3", "document-1", 1920, 1080)
val editor = InkCanvas(context, page)
editor.tool = InkTool.Pen(width = 10f)
container.addView(editor, -1, -1)

// In your confirmation button handler
editor.finish { result ->
    result.onSuccess { snapshot ->
        // Send this immutable snapshot to a worker for rendering.
    }.onFailure { error -> showError(error) }
}
```

iOS 在 Xcode 中加入仓库根目录的本地 Swift 包，链接 Trattile。

```swift
import Trattile

let page = try InkPage(id: "slides/3", contentRevision: "document-1", width: 1920, height: 1080)
let editor = InkCanvas(page: page)
editor.tool = try InkTool(penWidth: 10)
editor.frame = container.bounds
editor.autoresizingMask = [.flexibleWidth, .flexibleHeight]
container.addSubview(editor)

// In your confirmation button handler
editor.finish { result in
    switch result {
    case .success(let snapshot): renderOnWorker(snapshot)
    case .failure(let error): showError(error)
    }
}
```

## 使用签名面板

表单可以直接使用 `SignaturePad`。将它放入安全区内可用的矩形区域，给 Android 视图明确的宽高或使用 `MATCH_PARENT`。页面宽高比决定白纸的形状。面板接管画布的状态回调，提供完成、取消、撤销、重做和清空。需要自定义工具栏时可直接使用 `InkCanvas`。

```kotlin
val pad = SignaturePad(context, InkPage("receipt", "1", 1080, 540))
pad.onCancel = { container.removeView(pad) }
pad.onFinish = { result ->
    result.onSuccess { snapshot ->
        // On a worker, encode snapshot.png(720, 240, InkCrop.INK, 12).
        acceptSignature(snapshot)
    }.onFailure { error -> showError(error) }
}
container.addView(pad, -1, -1)
```

```swift
let pad = SignaturePad(page: try InkPage(id: "receipt", contentRevision: "1", width: 1080, height: 540))
pad.frame = container.bounds
pad.autoresizingMask = [.flexibleWidth, .flexibleHeight]
pad.onCancel = { [weak pad] in pad?.removeFromSuperview() }
pad.onFinish = { result in
    // On a worker, encode try snapshot.png(width: 720, height: 240, crop: .ink, padding: 12).
    handleSignature(result)
}
container.addSubview(pad)
```

示例中的错误展示和业务接收函数由应用实现。续写时用已经校验的快照构造面板。处理成功后移除面板。取消或编码失败时保留原稿。

iOS 签名面板的工具盘提供画笔、整笔橡皮、局部橡皮、撤销和重做。iOS 16.4 起，再次点开局部橡皮可调整直径。点当前工具可打开。在支持的 iPad 上，轻捏和轻点两下按系统偏好执行。选择上下文工具调板时，Apple Pencil Pro 可在笔尖附近呼出工具盘（iPadOS 17.5 起）。切换橡皮或上一个工具时在笔与橡皮之间切换。工具盘不接管颜色、笔刷属性和系统快捷指令。自定义画布可持有一个 `PencilPalette(canvas:onAction:)`，将动作交给已有的工具和历史命令。替换工具盘前调用 `detach()`。

## iOS 笔刷与橡皮

用 `InkBrush.available` 获取当前系统支持的笔型。通过 `try InkTool(penWidth: 12, argb: 0xff183458, kind: .pencil)` 选择铅笔，`try InkTool(eraserDiameter: 40, mode: .partial)` 选择局部橡皮，`InkTool.lasso` 选择套索。PencilKit 控制实际可用笔宽，整笔橡皮由系统判定命中范围。iOS 16.4 起，局部橡皮直径使用画布视图的点，受系统允许的范围限制。同一个直径在不同显示比例下会擦掉不同宽度的页面内容。更早的系统使用原生可变宽橡皮。低版本设备可能无法读取新版笔型。草稿保留遮罩下的轨迹，请勿用擦除给草稿脱敏。

批注编辑器挂到窗口后，设置 `editor.showsSystemTools = true` 打开系统工具盘。通过 `toolsFrame(in:)` 和 `onToolsFrameChange` 避让固定工具条。切到只读预览时应关闭工具盘。iOS 18 起面板还提供直线、矩形和椭圆。手势、悬停、侧旋和触感取决于系统设置、设备与笔型。系统工具盘接管时精简工具盘让出 Pencil 手势。

签名面板默认精简，需要全套工具时由宿主显式设置 `pad.allowsExtendedTools = true`。长按撤销或重做后左右滑动可预览历史，松手确认。自定义按钮可通过 `editor.enableHistorySlider(on: button)` 接入。自定义形状可用 `try InkTool(penWidth: 12, guide: .rectangle)` 绘制。

## Android 笔刷与橡皮

通过 `InkTool.Pen(width = 12f, argb = 0xff183458.toInt(), kind = InkBrush.NIB)` 切换笔刷。内置压感笔、等宽笔、荧光笔、虚线、宽尖笔和侧锋笔。颜色的高字节控制不透明度。侧锋笔根据设备提供的方向、倾角和压力改变形态。使用 `InkTool.Eraser(60f, EraserMode.PARTIAL)` 擦掉局部，默认 `STROKE` 擦掉整笔。草稿会保留被遮住的轨迹，擦除不能用来给可编辑文件脱敏。

自由书写时，带压力轴的触控笔用圆形笔尖绘制压感笔，压力从 0 到 1 对应所选宽度的 36% 到 132%，轻压区的粗细变化更明显。只要有有效接触，零压力仍会留下笔迹。手指和未提供压力的设备保留默认笔触。等宽笔不随压力变化。可在落笔后的状态回调读取 `hasActivePressureAxis`。旧草稿保留原压感笔轮廓，旧版阅读器不支持新圆形压感笔的笔型编码。

Android 输入中断时，`lastInputIssue` 区分采样和几何运算失败。后者可用 `lastFailedPathOp` 分辨命中检查或局部裁剪。失败的手势不会提交任何部分，也不会覆盖先前笔迹。

签名板可直接切换画笔、整笔擦和局部擦。默认只开放当前笔和两种橡皮，宿主可设置 `pad.allowsExtendedTools = true` 打开完整工具。扩展面板可调整笔型、宽度、RGB 颜色和不透明度。可拖动滑条粗调笔宽和橡皮直径，再用两侧的减号和加号按 0.1 页单位微调。点应用生效，点外侧或系统返回放弃本次调整。

自定义画布可持有 `InkPalette(editor)`，调用 `show()` 打开工具，调用 `selectPen()` 或 `selectEraser(EraserMode.PARTIAL)` 快速切换。多页编辑时，宿主可将同一份 `InkPalette.Preferences()` 作为构造函数的第二个参数，在页面间保留笔刷设置、两种橡皮的独立宽度及最近三种自定义颜色。当前工具、辅助模式与触控笔快捷橡皮分别由 `editor.tool`、`editor.guide` 和 `editor.shortcutEraser` 决定。

画笔配合 `editor.guide` 可画直线、矩形、椭圆或套索圈选后拖动。选择 `InkGuide.RULER` 后拖动尺身移动，拖两端旋转，沿边画线或在远处画平行线。直尺和选框只在编辑时显示，移动直尺不计入撤销记录。

支持悬停范围提示，笔侧键或倒置笔尖可临时使用 `shortcutEraser`。系统需向应用提供这些事件。长按撤销或重做可调出历史滑块，拖动预览后点应用确认，点外侧取消。自定义按钮可用 `editor.enableHistorySlider(button)` 接入。

## 临时指示

把透明的 `InkPointer(context, page)` 或 `InkPointer(page: page)` 放在内容上方，与画布共用居中等比适配的页面区域。默认用手指或笔接触页面显示红色激光点或聚光灯（`SPOTLIGHT` 或 `.spotlight`），抬起即消失。聚光灯会调暗圆形区域外的内容。把 `mode` 设为 Android 的 `InkPointer.Mode.FADING` 或 iOS 的 `.fading` 可临时圈画。抬手后默认停留 1200 毫秒，再用 600 毫秒淡出。

每个指示层有两个独立选项，默认都为 `false`。设置 `pointer.allowsStylusHover = true` 可恢复支持设备上的悬停指示。笔尖抬起后，系统再次报告悬停时仍能显示激光点或聚光灯，离开感应范围后消失。关闭悬停立即移除悬停效果，不中断接触。渐隐笔始终要接触才能画。设置 `pointer.stylusOnly = true` 会排除手指。设备没有可识别的笔时也不会改用手指。该选项不负责把手势转交给其他视图。指示层的设置不影响编辑器及其工具预览。

在主线程操作。可设置 `stylusOnly`、不透明的 `colorArgb` 和 `holdMillis`（0 至 10000）。Android 对后两项直接赋值，iOS 使用 `try setColorArgb(_:)` 和 `try setHoldMillis(_:)`。无效值会抛错并保留原设置。模式切换、改尺寸或卸载会清除指示。宿主隐藏页面、换页或切换输入归属时调用 `clear()`，避免编辑器和指示层同时接管触摸。最多保留 12 段消退轨迹，长线每 8192 个点分段。临时指示独立于笔迹，不参加撤销、保存、导出和回放。

## 回放已确认的墨迹

从 `finish` 成功返回的快照创建只读视图。将它放到与原稿等比对齐的背景上，回放时隐藏原编辑层，避免两份笔迹重叠。宿主可以独立决定在哪些视图中显示回放和临时指示，例如在回放上方叠加激光点。视图从零开始，以下调用都在主线程执行。

```kotlin
val replay = InkReplay(context, snapshot)
container.addView(replay, -1, -1)
replay.onChange = { updateProgress(replay.positionMillis, replay.completedStrokes) }
replay.speed = 1.5
replay.play()
```

```swift
let replay = InkReplay(snapshot: snapshot)
replay.frame = container.bounds
replay.autoresizingMask = [.flexibleWidth, .flexibleHeight]
container.addSubview(replay)
replay.onChange = { [weak replay] in
    guard let replay else { return }
    updateProgress(replay.positionMillis, replay.completedStrokes)
}
try replay.setSpeed(1.5)
replay.play()
```

- 宿主实现 `updateProgress`。时间单位为毫秒，`durationMillis` 是整页时长。视图挂到窗口后调用 `play()`，空页或未挂载返回 false。到达终点后再次播放会从区间起点开始。暂停用 `pause()`，离开窗口会暂停。宿主隐藏或切换页面时也应主动暂停。
- 支持 0.25 至 4 倍速。`stepBackward()` 和 `stepForward()` 按笔画终点跳转。`seekTo(ms)` 或 `try seek(toMillis: ms)` 可定位至当前区间内任意毫秒，含两端。定位、逐笔和改变区间均暂停播放。
- `setRange(a, b)` 或 `try setRange(fromMillis: a, toMillis: b)` 选择区间并回到起点，要求 0 ≤ a < b ≤ 整页时长。起点以前的批注保留为背景。`startMillis` 和 `endMillis` 标明当前区间，`isLooping` 控制循环，`resetRange()` 恢复整页并保留当前位置。Android 无效参数抛出 `IllegalArgumentException`，iOS 抛出 `InkFailure.invalidConfiguration`。
- 1 倍速依据每笔保留的采样时间展开，每笔至少 160 毫秒，笔间固定留 160 毫秒。规整图形使用合成时间。回放展示最终笔序和位置，不还原现实停顿、删改过程或撤销记录。局部擦过的笔画以最终可见形状整笔出现。在 iOS 上，PencilKit 可能把一笔切成多个独立片段。笔数、逐笔回放和整笔擦除按保留下来的原生片段处理，撤销仍以一次编辑为单位。播放过程中不展示被擦掉的轨迹。草稿仍须按私有数据管理。

## 可选的离线单行识别

Android 引入 `io.github.sandroxy:trattile-reading:0.1.0`（包 `com.sandrox.trattile.reading`，最低 API 24）。在宿主中创建 `InkReader(context)`，工作线程复用，退出时调用 `close()`。该组件在构建时按固定版本和 SHA-256 校验 [PP-OCRv6 small](https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx) 的模型和字典，随应用安装，在设备本地通过 ONNX Runtime 推理。首次离线构建需预备 Gradle 依赖，并用 `-PtrattileModelDirectory=/path/to/model` 指向原始 `inference.onnx` 与 `inference.yml` 所在目录。只接画布或算术不会引入这些资源。应用首次使用无需登录、联网或下载模型。

iOS 增加产品并导入 `TrattileReading`。默认用系统 Vision 处理选区图像，默认请求简体中文与美国英语。系统可用语言和效果可能随设备与系统版本变化。使用支持该 API 的工具链时，iOS 27 及以上可显式设置 `allowWholeStrokes: true`，尝试用 PencilKit 处理完整可见的受支持笔画。选区切过笔画、存在遮罩或不具备所需能力时仍走图像识别。完整笔画四周留白充足时，识别图像按笔迹范围采样。对于稀疏细线，可在请求英语的前提下给 `InkReader.read` 传入 `includeLatinAlternatives: true`。补充识别最多尝试两次，合并后最多返回三项，保留原首选。只在补充识别的副本上加粗细线，窄行还会适当拉宽。常规识别没有结果时，补充识别可独立返回候选，也可能读空。首选含两个或更多基本汉字或扩展 A 汉字时跳过这次额外识别。额外推理会增加耗时。

先等待 `finish` 成功，再在后台处理该快照内明确选中的一行。区域使用页面坐标，需完全落在页面内。示例假设页面尺寸足够。

```kotlin
// On a worker, reuse the reader and close it when the owner exits.
val line = InkLine.select(snapshot, RectF(20f, 40f, 880f, 240f))
val result = reader.read(line)
```

```swift
let line = try InkLine(snapshot: snapshot, region: CGRect(x: 20, y: 40, width: 860, height: 200))
let result = try await InkReader.read(line)
```

- `line.image` 是去掉空白边缘后加少量白边的可见笔迹，供核对。不会读取底图、其他页面、临时指示或被擦除的路径。图像识别只接收裁出的图像，不要将签名送入识别流程。
- Android 的 `reader.read(line, includeRaisedDigits = true)` 可以额外检查短行开头数字右上方的一枚独立小数字。底横较长或外框重叠时，按实际墨迹判断能否分开。整行结果仍排第一。只有小字能单独读成一位数字、正文重读与整行结果相符时，才会追加带上标的候选。最多增加两次本地推理。粘连、多位上标、跨字和其他位置可能没有候选。布局提示与计算核对要求保持不变。
- `result.candidates` 是可编辑的候选。空选区、疑似多行、过长、引擎不可用或无结果均可能失败。Kotlin 可读取 `InkReadingException.issue`，Swift 可捕获 `InkReadingIssue`。无效区域使用画布的输出错误。多行可能相连，单行也可能被拆开。不能从可计算性反推字义。
- `requiresLayoutReview` 提醒宿主留意选区边缘、长间隔，以及与主体分离的上下标或点。检查只使用可见墨迹，即使横向投影重叠也会检查连通性。笔画相连时仍可能漏报。每次计算前都应要求用户对照原笔迹明确核对当前算式，即使没有布局提示。更换候选、修改文字或重选后应撤销核对状态和旧答案。
- `InkLineIndex` 只在内存中保存宿主主动 `confirm` 的文字和区域，最多 64 行，每行最多 256 个 UTF-16 单元。相同区域再次确认会替换文字。`find` 做不区分大小写的子串查找，只定位整行。单线程管理，在编辑、换页或更换画布时丢弃索引和未完成请求。修订号仅在同一编辑会话内有效。
- 宿主决定何时复制、交付或丢弃结果。请勿自动粘贴、覆盖笔迹、持久化识别内容或根据未核对的候选给出答案。

## 可选的单行算术

单独接入 Android 的 `io.github.sandroxy:trattile-math`（包 `com.sandrox.trattile.math`）或 Swift 的 `TrattileMath`。这两个组件都无需画布、模型或网络。仅将**已核对**的算式传给 `InkArithmetic.evaluate`，例如 `12.5 × 4 − 3 =` 返回 `47`。Swift 使用 `try`，失败抛出 `MathIssue`，Kotlin 读取 `MathFailure.issue`。不要通过识别候选是否能算来猜题。

支持十进制数字、正负号、加减乘除（含 ×、÷、*、/）、配对圆括号和可选的末尾等号。允许明确对应的全角写法。只接受显式运算，拒绝字母替代、相邻数字间空格、隐式乘法、上下标、已写答案和单位。每个数最多 12 位数字，其中小数最多 8 位。整行最多 256 个 UTF-16 单元、64 个词元及 8 层括号。分数先约分，运算值限定在对称的 64 位有符号整数范围内。最多 12 位小数可精确表示时展示十进制，否则返回约分后的分数。除零或超限明确失败。

## 编辑与交付

- 每个编辑器绑定一页。尺寸和笔宽使用页面逻辑单位。画布居中等比适配，宿主对底图和画布一起做缩放、平移或旋转。换内容时更换内容修订标识。
- 主线程操作画布。默认接受手指或笔，`stylusOnly` 限制笔输入。可选整笔或局部橡皮，`undo`、`redo`、`clear` 支持当前会话最近 64 次编辑。历史滑块预览期间，完成、撤销、重做和清空均返回忙碌。先确认或取消预览，再执行操作。取消整次编辑时丢弃工作副本。用 `state` 和 `onStateChange` 更新操作入口。
- 用户点完成、切页或关闭时调用 `finish`，等待成功再离开。回调可能同步执行。接触中拒绝完成，已抬手的笔等待确认。忙碌时请等待前一请求，中断后应保留原稿并提示重试。`committed` 仅供查看最近确认版本。
- iOS 从抬笔时开始等待末笔确认。若系统在绘图手势成立前取消了手部接触且没有新增笔迹，这次接触不会增加待确认笔数。空闲时若原生画布与已确认笔迹完全一致，未产生笔迹的接触会在超时后自动结束等待。清空只会短暂等待末笔。撤销清空可恢复已确认的笔画。其他命令如因末笔超时返回 `interrupted`，请核对保留的内容，补写后再试。
- 两端如遇 `state.interrupted` 为真，提示用户核对内容，在编辑器挂到窗口后调用 `resumeInput()`。这会保留已确认笔迹和撤销、重做记录，舍弃未确认的操作。恢复不会自动重试或提交。签名板已提供继续入口。可用 `lastInputIssue` 查询本次会话最近一次异常。
- 对同一份快照在后台调用 `png` 或 `draft`。整页默认透明，签名可用 `InkCrop.INK` 或 `.ink` 裁切。输出宽、高和四边留白以像素计，居中等比，每边上限 8192，总量上限 1200 万像素。空页可导出透明整页，裁签名时返回无墨迹错误。
- `InkSnapshot.restore` 核对页标识、内容修订和尺寸。草稿仅供同平台可信来源续写，可能含笔迹样本和时间信息。上限 16 MiB、4096 笔，Android 另限 40 万采样。恢复后重新开始撤销历史。业务上传若只需成品，请仅使用 PNG。
- 库不自动保存、联网或认证签名。两端原生笔形、触笔响应和橡皮命中边缘可能略有差异。真机手感、低版本覆盖及正式制品消费仍需验收。
