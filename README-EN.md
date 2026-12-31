# Trattile

[中文](README.md) · [Development and validation](DEVELOPMENT.md)

Native digital ink for Android and iOS. Write, draw or sign on a blank page, or overlay transparent ink on a host image, document or slide. Your app owns page identity, presentation, storage and business approval.

## Integrate from source

Development version. The Android project targets a minimum of API 23 and compiles with SDK 36. The iOS deployment target is 15. Device coverage at those minimums still needs verification.

Add `includeBuild("../trattile/native/android")` in the host settings.gradle, enable Google Maven and Maven Central, then add `implementation("io.github.sandroxy:trattile:0.1.0")` to the application module. Use Kotlin and import `com.sandrox.trattile.*`.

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

In Xcode add the repository root as a local Swift package and link Trattile.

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

## Use the signature pad

Mount `SignaturePad` inside your safe area. Give it explicit dimensions or `MATCH_PARENT` on Android. The page aspect ratio determines the paper shape. The pad uses the canvas state callback to drive Done, Cancel, Undo, Redo and Clear. Use `InkCanvas` directly for a custom toolbar.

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

The app implements error presentation and acceptance functions. Pass a restored snapshot to the pad to resume editing. Remove the pad after acceptance. Keep the previous version on cancellation or encoding failure.

On iOS, tap the current tool for a pen, stroke and partial erasers, undo and redo. Reopen the partial eraser to adjust its diameter on iOS 16.4 or later. On supported iPads, squeeze and double-tap follow the system preferences. With the contextual palette selected, squeezing Apple Pencil Pro opens these controls near the tip on iPadOS 17.5 or later. The eraser and previous-tool preferences toggle between pen and eraser. The palette leaves colors, ink attributes and system shortcuts untouched. For a custom editor retain a `PencilPalette(canvas:onAction:)`, route actions to your existing tool and history commands, and call `detach()` before replacing the palette.

## iOS brushes and erasers

Query `InkBrush.available` on the running system. Select a pencil with `try InkTool(penWidth: 12, argb: 0xff183458, kind: .pencil)`, a partial eraser with `try InkTool(eraserDiameter: 40, mode: .partial)` or the lasso with `InkTool.lasso`. PencilKit determines native width ranges and whole-stroke hit testing. On iOS 16.4 and later the partial eraser uses canvas view points, clamped to the system range. The same diameter covers a different amount of page space at different display scales. Earlier systems use the native variable-width eraser. Older systems may lack newer inks. Drafts preserve masked paths and cannot be redacted by erasing.

Set `editor.showsSystemTools = true` for the system picker on an active annotation page. Observe `onToolsFrameChange` and use `toolsFrame(in:)` to avoid docked controls. Hide it during read-only previews. On iOS 18 and later it includes custom line, rectangle and ellipse tools. Gestures, hover, roll and haptics depend on the device, tool and user preferences. The compact palette suspends its Pencil gestures while the system picker is active.

SignaturePad uses the compact set by default. Set `pad.allowsExtendedTools = true` to expose the unrestricted picker. Long-press Undo or Redo and slide horizontally to preview history. Release to confirm. Attach this gesture to a custom button using `editor.enableHistorySlider(on: button)`. Select a guide programmatically with `try InkTool(penWidth: 12, guide: .rectangle)`.

## Android brushes and erasers

Set `InkTool.Pen(width = 12f, argb = 0xff183458.toInt(), kind = InkBrush.NIB)` to switch brushes. Choose a pressure pen, monoline, highlighter, dashed line, broad nib or shading brush. The high byte controls opacity. Shading responds to available tilt, orientation and pressure axes. Select `InkTool.Eraser(60f, EraserMode.PARTIAL)` to remove part of a mark. The default is `STROKE`. Editable drafts retain hidden paths. Never use erasing to redact a draft.

For freehand input with a stylus pressure axis, the pressure pen uses a round tip. Pressure from 0 to 1 maps to 36% through 132% of the chosen width, with more variation at light pressure. A valid contact still leaves ink at zero pressure. Fingers and devices without a pressure axis retain the default stroke. Monoline stays uniform. Read `hasActivePressureAxis` in the state callback during contact. Existing drafts keep their original pressure pen outline. Older readers do not understand the new round pressure tip code.

On Android, `lastInputIssue` distinguishes invalid samples from geometry failures. For a geometry failure, `lastFailedPathOp` identifies intersection or subtraction. An interrupted gesture never commits a partial edit or overwrites earlier ink.

SignaturePad exposes one-tap pen, stroke eraser and partial eraser shortcuts. It limits the tool sheet to the current pen and both erasers unless the host sets `pad.allowsExtendedTools = true`. The extended sheet includes brushes, width, RGB color and opacity. Drag the width slider for coarse changes, then use the minus and plus buttons to adjust pen width or eraser diameter by 0.1 page units. Apply confirms the settings. Tap outside or press Back to cancel.

Retain an `InkPalette(editor)` and call `show()` to open the sheet. Use `selectPen()` or `selectEraser(EraserMode.PARTIAL)` for shortcuts. Pass a shared `InkPalette.Preferences()` as the second constructor argument to retain brush settings, separate eraser widths and the last three custom colors across pages. The host controls the active `editor.tool`, `editor.guide` and `editor.shortcutEraser` for each editor.

Set `editor.guide` with a pen for a line, rectangle, ellipse or lasso. Drag inside a selection to move it. With `InkGuide.RULER`, drag the center to move, turn either end to rotate and draw along an edge or farther away for parallel lines. The ruler and selection bounds are editor overlays. Moving the ruler leaves history unchanged.

Where reported by the device, hover previews the tool diameter and the primary stylus button or an inverted tip temporarily uses `shortcutEraser`. Long-press Undo or Redo to open the history slider, drag to preview, then apply or tap outside to cancel. Use `editor.enableHistorySlider(button)` on custom controls.

## Temporary pointers

Place a transparent `InkPointer(context, page)` or `InkPointer(page: page)` over the same centered, aspect-fit content as the editor. By default, the red laser and the spotlight (`SPOTLIGHT` or `.spotlight`) appear on finger or pen contact and disappear on lift. The spotlight dims content outside a circular window. Set `mode` to Android's `InkPointer.Mode.FADING` or iOS's `.fading` to draw temporary marks. They stay for 1200 ms after lift and dissolve over 600 ms.

Each pointer has two independent options, both initially `false`. Set `pointer.allowsStylusHover = true` to restore hover on supported devices. When the system reports hover after lift, the laser or spotlight can reappear until the pen leaves range. Disabling hover removes the hover effect immediately without interrupting contact. Fading ink always requires contact. Set `pointer.stylusOnly = true` to exclude fingers even when no pen is available. This does not route gestures to other views. Neither option changes the editor or its tool previews.

Use the main thread. Configure `stylusOnly`, opaque `colorArgb` and `holdMillis` (0 through 10000). Assign these properties directly on Android. On iOS use `try setColorArgb(_:)` and `try setHoldMillis(_:)` for color and hold time. Invalid values throw and leave the previous settings intact. Changing modes, resizing or detaching clears the pointer. Call `clear()` when hiding or replacing the page or transferring input between the editor and the overlay. At most 12 released segments are retained. Long traces split every 8192 points. Pointer activity never enters history, drafts, exported images or replay.

## Replay confirmed ink

Create a read-only view from the snapshot returned by a successful `finish`. Align the view with the same aspect-fit content. Hide the editor to avoid double ink. The host chooses which views show playback and temporary pointers. For example, a laser can sit above the player. Playback starts at zero. Use the main thread throughout.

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

- Implement `updateProgress` in the host. Times are in milliseconds. `durationMillis` is the full page duration. Call `play()` after window attachment. Empty or detached players return false. Playing again at the end restarts at the range start. Use `pause()` when hiding or switching pages. Detachment also pauses playback.
- Set speed from 0.25 through 4. Use `stepBackward()` and `stepForward()` for stroke endpoints. Use `seekTo(ms)` or `try seek(toMillis: ms)` inside the current range, including both ends. Seeking, stepping and range changes pause playback.
- Select an interval with `setRange(a, b)` or `try setRange(fromMillis: a, toMillis: b)` where 0 ≤ a < b ≤ duration. This rewinds to its start with earlier ink visible. Read `startMillis` and `endMillis`, toggle `isLooping` or use `resetRange()` to restore the full page at the current position. Invalid arguments raise `IllegalArgumentException` on Android or throw `InkFailure.invalidConfiguration` on iOS.
- At 1×, retained sample times drive each stroke, with a minimum duration of 160 ms per stroke and a fixed 160 ms between strokes. Guided shapes use synthetic times. Replay shows final stroke order and positions. Real pauses, deleted ink, edits and undo history are excluded. Partially erased strokes appear in one step in their final visible shape. On iOS, PencilKit may split a stroke into separate fragments. Counting, stepping and whole-stroke erasure operate on the surviving native fragments. Undo still reverses one edit at a time. Keep editable drafts private.

## Optional offline line recognition

On Android add `io.github.sandroxy:trattile-reading:0.1.0` (package `com.sandrox.trattile.reading`, API 24+). Reuse an `InkReader(context)` on a worker and call `close()` there at teardown. The build verifies a pinned [PP-OCRv6 small](https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx) model and dictionary by SHA-256. Inference uses ONNX Runtime locally. For a first offline build, provision the Gradle dependencies and pass `-PtrattileModelDirectory=/path/to/model` with the original `inference.onnx` and `inference.yml`. Neither the canvas alone nor arithmetic pulls in the model. No account, network connection or model download is required at first use.

On iOS add and import `TrattileReading`. Vision reads the selected image with Simplified Chinese and US English requested by default. Languages and results depend on the system. With a matching toolchain and iOS 27 or later, `allowWholeStrokes: true` opts into PencilKit recognition of eligible, complete visible strokes. Cropped or masked strokes and unavailable capabilities use the image route. Selections with room around complete strokes use ink-relative sampling. If the requested languages include US English, `includeLatinAlternatives: true` on `InkReader.read` can add options from an English pass on sparse fine ink, even after an empty result. Up to two extra passes produce at most three choices in total. They preserve any first choice. Only these copies thicken fine lines and can widen narrow groups. If the main pass found no text, the extra passes can supply candidates or still return no result. They are skipped when the first choice contains at least two basic or Extension A Han ideographs. Additional processing costs time.

Wait for `finish` to succeed. Process an explicitly selected line from that snapshot off the main thread. Regions use page coordinates and must fit entirely on the page. These examples assume a sufficiently large page.

```kotlin
// On a worker, reuse the reader and close it when the owner exits.
val line = InkLine.select(snapshot, RectF(20f, 40f, 880f, 240f))
val result = reader.read(line)
```

```swift
let line = try InkLine(snapshot: snapshot, region: CGRect(x: 20, y: 40, width: 860, height: 200))
let result = try await InkReader.read(line)
```

- `line.image` previews visible ink with whitespace trimmed and a small white border. Backgrounds, other pages, temporary pointers and erased paths stay out. Only the crop goes to image recognition. Keep signatures out of recognition.
- On Android, `reader.read(line, includeRaisedDigits = true)` can check one isolated digit above and to the right of a leading digit on a short line. The layout check uses the ink itself to handle long bottom strokes and overlapping bounds. The full line result stays first. A superscript alternative requires a separate single-digit reading and a corroborating baseline reading. This costs up to two extra local inferences. Joined marks, multiple raised digits and other positions may yield no alternative. Keep the layout warning and calculation review in place.
- Treat `result.candidates` as editable suggestions. Empty regions, suspected multiple lines, excessive width, unavailable engines and missing results are reported through `InkReadingException.issue` in Kotlin or `InkReadingIssue` in Swift. An invalid region uses the canvas output error. Lines may merge or split. Never choose a transcription because it can be evaluated.
- `requiresLayoutReview` flags edge contact, long gaps and detached marks such as raised digits or dots. It checks visible ink connectivity even where projections overlap. Touching marks can still escape detection. Require explicit review of the current expression against the ink before calculation, even without a layout warning. Invalidate approval and any previous answer on a different selection, candidate or edit.
- `InkLineIndex` keeps at most 64 explicitly confirmed lines of 256 UTF-16 units each in memory. Calling `confirm` on the same region replaces its text. `find` searches case-insensitive substrings and locates the whole line. Use a single thread. Discard the index and pending requests on edits, page changes and editor replacement. Revision numbers apply only within a single editing session.
- Let the host decide when to copy, deliver or discard results. Avoid automatic clipboard writes, replacing ink, persisting transcriptions and answering unreviewed candidates.

## Optional single-line arithmetic

Use `io.github.sandroxy:trattile-math` (Android package `com.sandrox.trattile.math`) or `TrattileMath` in Swift. Neither needs a canvas, recognition model or network. Pass a reviewed expression to `InkArithmetic.evaluate`. For example, `12.5 × 4 − 3 =` gives `47`. Swift throws `MathIssue`. Kotlin exposes `MathFailure.issue`. Never rank recognition candidates by whether they parse.

Accept decimal literals, signs, explicit addition, subtraction, multiplication and division (including ×, ÷, * and /), round brackets and an optional final equals sign. A small allowlist maps fullwidth forms. Reject letter substitutions, spaces inside numbers, implicit multiplication, superscripts, completed equations and units. Limits are 12 digits per number including at most 8 fractional digits, 256 UTF-16 units, 64 tokens and 8 levels of parentheses. Checked arithmetic uses reduced fractions with symmetric signed 64-bit bounds. Return exact decimals with at most 12 fractional digits, otherwise a reduced fraction. Division by zero and overflow fail explicitly.

## Editing and delivery

- Bind one page to each editor. Dimensions and brush widths use logical page units. The canvas centers and fits the content. Transform the background and canvas together when zooming, moving or rotating. Change the content revision when replacing the background.
- Edit on the main thread. Finger and pen input are enabled by default. Set `stylusOnly` to restrict input. Choose whole-stroke or partial erasure. Use `undo`, `redo` and `clear` with up to 64 edits per session. During a history preview, finish, undo, redo and clear return a busy error. Confirm or cancel the preview before issuing a command. Discard a working copy to cancel editing. Drive controls from `state` and `onStateChange`.
- Call `finish` when confirming, switching pages or closing. Wait for success before leaving. Completion can be synchronous. Live contact blocks delivery. Released strokes wait for confirmation. If busy, wait for the previous request. On interruption keep the original and offer a retry. Use `committed` only to inspect the last confirmed version.
- On iOS, the confirmation window starts at tool lift. A direct touch cancelled by the system before drawing begins adds no pending stroke if it leaves no ink. While idle, a contact with no ink change expires automatically if the native drawing still matches the confirmed strokes. Clear waits briefly for the last stroke. Undoing a clear restores confirmed ink. If another command returns `interrupted` after a timeout, check the remaining ink and redraw as needed before retrying.
- When `state.interrupted` is true on either platform, offer to review the result and call `resumeInput()` with the editor attached. This preserves confirmed ink and undo/redo history, discards the unconfirmed edit and never retries a command or delivers a result. SignaturePad includes a resume button. Inspect `lastInputIssue` for the latest session diagnostic.
- Call `png` and `draft` on the same snapshot on a worker. Full-page images are transparent. Choose `InkCrop.INK` or `.ink` to crop a signature. Dimensions and padding are in pixels. Images preserve aspect ratio and center within an output of at most 8192 pixels per side and 12 million pixels total. An empty page renders transparent and an empty crop reports no ink.
- `InkSnapshot.restore` checks page ID, content revision and size. Drafts contain private samples and timing. Use only trusted drafts from the same platform. Limits are 16 MiB and 4096 strokes, with an additional 400,000 sample limit on Android. Restoring starts fresh history. Share only PNG when the recipient needs a flat image.
- The SDK does not persist, transmit or authenticate signatures. Native pen shapes, stylus response and eraser hit boundaries can differ. Physical feel, minimum OS coverage and final artifact consumption require separate validation.
