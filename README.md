# LOCA Client

Client application for **LOCA: Localized Offline Comb Analyzer**.

LOCA is an Android app for scanning honeycomb images offline, running an on-device TensorFlow Lite model, summarizing detected cell categories, and tracking past scan results locally.

## Current Status

The app can:

- Capture a hive image with the camera or import one from local storage.
- Run offline model inference from `app/src/main/assets/best_float32.tflite`.
- Count detected cell categories: capped, eggs, larvae, and other.
- Derive a basic hive health status from scan counts.
- Save completed scans locally with Room.
- Display latest scan and past scan history on the dashboard.
- Open a saved past scan in the results screen.

The app still has placeholder recommendation content and needs device/emulator validation for the full camera/gallery flow.

## Tech Stack

- Kotlin
- Android Jetpack Compose
- Material 3
- Navigation Compose
- Room
- Coil
- TensorFlow Lite / LiteRT
- Gradle Kotlin DSL

## Project Structure

```text
app/src/main/java/com/artificialigorots/locaclient/
├── MainActivity.kt
├── ai/
│   └── HiveAnalyzer.kt
├── data/
│   ├── local/
│   │   ├── AppDatabase.kt
│   │   └── ScanDao.kt
│   ├── model/
│   │   └── ScanRecord.kt
│   └── repository/
│       └── ScanRepository.kt
├── ui/
│   ├── screens/
│   │   ├── CameraScreen.kt
│   │   ├── DashboardScreen.kt
│   │   ├── RecommendationsScreen.kt
│   │   └── ResultScreen.kt
│   └── theme/
├── util/
│   └── ImageStorageHelper.kt
└── viewmodel/
    └── HiveViewModel.kt
```

## Core Flow

1. User opens the scan flow from the floating `Scan` button.
2. `CameraScreen` captures or imports an image URI.
3. `HiveViewModel.analyzeImage()` converts the URI to a bitmap.
4. `HiveAnalyzer` runs the offline model and returns a `ScanSummary`.
5. `ImageStorageHelper` saves the source image under app-private storage.
6. `ScanRepository` inserts a `ScanRecord` into Room.
7. `DashboardScreen` observes `scanHistory` and renders latest scan plus past scans.
8. `ResultScreen` renders either the current scan result or a selected historical scan.

## Local Development

Open the project in Android Studio or build from the terminal.

Useful commands:

```bash
sh gradlew :app:compileDebugKotlin
sh gradlew :app:testDebugUnitTest
sh gradlew :app:assembleDebug
```

If `./gradlew` fails with permission denied, use `sh gradlew ...` or make the wrapper executable:

```bash
chmod +x gradlew
```

## Verification Status

Last verified locally:

- `sh gradlew :app:compileDebugKotlin` passed.
- `sh gradlew :app:testDebugUnitTest` passed.
- `sh gradlew :app:assembleDebug` passed.

Not yet verified:

- Camera capture on a physical Android device.
- Gallery import on a physical Android device.
- Saved image thumbnails on real device storage.
- Full navigation flow on an emulator or phone.

## Feature Tracker

| Area | Status | Notes |
| --- | --- | --- |
| Camera capture | Built, needs device test | Uses `ActivityResultContracts.TakePicture` and `FileProvider`. |
| Gallery import | Built, needs device test | Uses `ActivityResultContracts.GetContent`. |
| Offline model inference | Built | Model is loaded from app assets. |
| Cell counting | Built | Counts capped, eggs, larvae, and other detections. |
| Hive health summary | Built | Basic rule-based status in `ScanSummary`. |
| Local scan persistence | Built | Room stores timestamp, image path, and counts. |
| Dashboard latest scan | Built | Shows status, date, and total cells. |
| Dashboard past scans | Built | Shows saved scan rows with thumbnail, status, and timestamp. |
| Open historical report | Built | Tapping a history row opens that saved scan in results. |
| Report screen metrics | Built | Shows health, total cells, brood ratio, and category counts. |
| Recommendations screen | Placeholder | Needs real recommendations from latest or selected scan. |
| Delete scan history | Missing | No delete/clear history action yet. |
| Report image preview | Missing | Historical reports do not show the saved scan image yet. |
| History filtering/search | Missing | No date grouping, search, or filters yet. |
| Instrumented tests | Partial | DAO test exists; Compose/navigation/device flows need coverage. |
| Branding/UI polish | Partial | Dashboard and recommendations still use placeholder logo blocks/text. |

## Known Placeholders

- `RecommendationsScreen` still contains placeholder status, recommendation text, and metric cards.
- Dashboard header still uses a simple `Bee` text block instead of final branding.
- Empty results state says `Waiting for image...` when no scan is selected.
- Backup/data extraction XML files still contain default Android template comments.

## Recommended Next Work

1. Connect `RecommendationsScreen` to `HiveViewModel` and generate recommendations from scan counts.
2. Add saved scan image preview to `ResultScreen`.
3. Add delete/clear actions for history records and remove stored image files.
4. Add an emulator or physical-device test pass for camera, gallery import, and history thumbnails.
5. Replace placeholder branding and recommendation copy.

