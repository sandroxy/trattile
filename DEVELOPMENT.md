# Development

The SDK lives in native/android/trattile and native/ios/Sources/Trattile. The root plugin.json holds the source version. Swift Package Manager resolves the source checkout directly. No published package is implied by this version.

## Ownership

- An InkCanvas is a main-thread working copy for a fixed page and content revision. Size changes adjust its fit. The host owns navigation and applies the same presentation transform to underlying content and ink.
- Android keeps live and committed strokes in separate display lists. At 32 strokes, the confirmed layer can use a hardware texture if the editor is untransformed, hardware accelerated, at most 4096 pixels per side and at most four megapixels (4 × 1024 × 1024). The layer is discarded on detachment. Test actual window pixels before and after crossing the threshold, transforming the parent and clearing. AndroidX Ink renders the in-progress stock brush. Pointer release finishes the geometry synchronously. For committed marks, the editor, tool preview and bitmap export fill the same cached outline used for hit testing. This avoids vertical spikes seen when drawing packed meshes on a hardware canvas. Verify fill and overlap behavior before adding a new brush, especially one with textures or color effects.
- Different Android input positions sharing one millisecond receive successive model times. These times are unsuitable for timing measurements.
- Android subtracts eraser outlines from native brush geometry. Each immutable mark carries its visible shape and shared cuts. Draft v2 retains brush codes, transforms and cuts and reads original v1 pressure pen drafts. The nib and shading tips sweep a native Path over public Ink samples, independent of restricted brush APIs.
- Android tool preferences are scoped to their owner. Only Apply commits pending brush and recent color settings. Page changes may carry the tool and preferences, while selection and ruler position stay local to one editor. The ruler draws on the live layer and commits a guided line only for a drawing gesture.
- iOS uses PencilKit with a fixed light ink appearance. Confirm pen appends only from drawing changes. Eraser and lasso edits may instead change masks, transforms or stroke counts in either direction. Treat one gesture as one edit and an empty sweep as no edit. A tool end can precede the final pressure update or a cancellation. Keep the recognizer active while waiting. An explicit clear waits up to 400 ms for pending ink, then discards unconfirmed contacts. Other edits time out after three seconds with an interruption and no result. Retire the old input surface before resuming from confirmed history. If the editor remains interrupted, present the resume action when attached. Preserve both history stacks, discard the failed gesture and reject stale callbacks. Never silently retry a pending command.
- Pencil shortcuts use the same pen, erasers and history commands as the on-screen controls. Retain one palette per active editor. Respect the system preference and handle only the end of a squeeze. Check real Pencil delivery, hover placement, cancellation and palm rejection on hardware.
- An unrestricted editor can attach PKToolPicker. Keep its Pencil interactions exclusive with the compact palette. Use native canvas zoom so selection handles, hover and the ruler remain in screen coordinates. Shapes are real PencilKit strokes with sampled edges. Shape sample times are synthetic. Dismiss tools and remove observers on preview, page changes, timeouts and teardown.
- An iOS input issue records one cause, command if present, and pending count in memory. It must never include paths, image data, identifying text or raw input events. A recovered clear may have a timeout recorded without an error.
- History has one owner per editor. Each pen stroke and successful eraser sweep is a separate edit. A new edit branches from the current version. Clear is undoable. Reopening a draft starts a new history.
- Keep native undo and the host buttons on the same history. A history preview must not change committed content, move the revision counter or allow delivery. All edit commands including clear return busy until preview ends. Cancel previews on detach.
- InkSnapshot is independent of window and viewport. Rendering clips to page bounds. An ink crop fits visible brush bounds into the requested pixel box. External images must not contain controls, helper lines, background content or private samples.
- Keep native ink names alongside PencilKit archives. iOS 18.5 can decode monoline as pen, changing its shape. Restore known monoline conversions and reject unexpected substitutions. The original pen-only draft format remains readable.
- Draft formats are versioned, platform-local and intended for trusted app data. Checksums detect corruption. They provide no authenticity or confidentiality.

## Verification

Use Xcode with an iOS simulator, Android SDK 36 and JDK 17 or 21. Set ANDROID_SERIAL to the selected emulator and IOS_SIMULATOR_ID to an existing simulator UUID.

```sh
(cd native/android && ./gradlew --max-workers 2 :trattile:assembleRelease :trattile:lintDebug \
  :trattile-math:test :trattile-reading:assembleRelease :trattile-reading:lintDebug \
  :trattile:connectedDebugAndroidTest :trattile-reading:connectedDebugAndroidTest)
xcodebuild -scheme Trattile-Package -destination "platform=iOS Simulator,id=$IOS_SIMULATOR_ID" \
  -parallel-testing-enabled NO -derivedDataPath .build/DerivedData -jobs 2 test
```

Build the unsigned device consumer with both Xcode 26 and Xcode 27 when changing PencilKit integration. Swift 6.3 must never resolve the iOS 27-only content version or stroke recognizer. Gate these references at compile time as well as at runtime. Retain the same content limit for the canvas, picker and draft validation.

Check signature, freehand and slide workflows in the independent consumers. Switch between them with distinct ink, tools and undo states. Check immediate finish, rapid writing, cancellation, resize, detach, repeated page changes, reopening and image alignment. Compare the same curve during contact, after release, in the preview and on reopening. Check actual window pixels as well as exported bitmaps. Exercise light and dark appearances and both supported demo languages. Validate tactile latency, stylus pressure, palm rejection and memory under sustained use on physical devices. An isolated source build does not establish binary distribution readiness.

The Android Gradle wrapper is from [Gradle 8.13](https://github.com/gradle/gradle/tree/v8.13.0). See the [distribution license](third-party/gradle/LICENSE) and [notices](third-party/gradle/NOTICE). AndroidX Ink is resolved by Gradle from Google Maven. See [AndroidX Ink](https://developer.android.com/jetpack/androidx/releases/ink) and the AndroidX artifacts' Apache 2.0 notices. Apple PencilKit is supplied by the operating system.

## Reading and arithmetic

- Keep reading and arithmetic opt-in. No background OCR, page scans, remote processing or automatic calculation. Work from a frozen snapshot on a worker. The host checks owner, page, revision and selection before accepting any callback. Drop local projections on edit, navigation or teardown. Confirmation only affects the in-memory line index. Never put recognition data in drafts, diagnostics or replay.
- Exercise empty, masked, moved, cropped, raised and separated input. Include overlapping projections of disconnected marks at different stroke widths. Layout checks use a bounded scanline fill of the scratch mask from a reference row two thirds down the ink bounds. Keep the OCR image intact. A connected mark or a mark crossing the row can escape detection, so a missing warning never authorizes calculation. Check a cold offline installation independently from an offline build. The optional Android reader requires API 24, ONNX Runtime and the pinned assets defined in its Gradle file. Keep upstream notices and rerun the bilingual fixtures when changing the engine. Do not replace the model or dictionary independently. A library build alone does not verify packaging by a consumer.
- Keep explicit bounds on images, inference dimensions, entries and arithmetic. Run the same TSV and generated identities in both implementations. Test recognized text, manual corrections and checked arithmetic independently. An OCR match on synthetic strokes says nothing about a real writer's accuracy. Test iOS 27 whole strokes, unsupported languages, real writing, disconnected cold launches, sustained memory use and false readings on target devices before enabling any automatic behavior.

## Presenting and replaying

- Keep temporary ink independent of the editor. It owns one active pointer, prefers a pen and clips to the fitted page. Clear it on handoff. It must never reach a history, draft, replay or export.
- Default to contact for all indicators. Test hover opt-in independently from pen-only filtering, including hover during contact, lift, exit, cancellation, policy changes, fading and page changes. Synthetic events check the policy and rendering. Actual pen delivery and transitions require supported hardware.
- Keep input policy and rendering local to each view. The host chooses which layers appear together, where to display them and how to route navigation. Keep sample content and workflows in consumers.
- Replay the final native strokes from a single confirmed snapshot. Use elapsed input times only as an animation model. Reserve at least 160 ms per stroke plus a 160 ms gap. Masked strokes use one 160 ms step without following the hidden path. Never expose the motion of a cursor over erased ink.
- A replay clock uses monotonic elapsed time and a new anchor on rate changes. Seeking and range changes pause. Step to exact stroke endpoints bounded by the active interval. Stop ticking when detached or hidden. Replacing a page must retire callbacks from the previous player.
- Android clips final stroke outlines. iOS rasterizes a native prefix and optional current stroke on a worker, one request in flight per player. For a selected range, retain at most one additional prefix image containing only the strokes complete at its start. Drop it on a new range, raster scale change or detachment. Check both prefix and size before displaying a result. Verify backwards seeking while rasterizing, masked and transformed ink after draft restore, and that the editor and its undo history survive presentation.
