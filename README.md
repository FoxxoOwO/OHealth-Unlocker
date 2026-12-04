# OHealth Unlocker

**LSPosed module unlocking newer watch health features in International OHealth (`com.heytap.health.international`) on older OnePlus Watch models such as the OnePlus Watch 2R.**

Several newer OHealth features — **Mind and Body**, **Daily Achievements**, **60s Wellness Overview**, **Sun Exposure**, **Workout / Running Recommendations (AI Trainer)**, **Live Alerts**, **Fall Detection**, and **World Clock** — are hardware-gated in the app to newer models (e.g., Watch 3 / OPPO Watch X2), or expect firmware payloads that older Wear OS watches do not emit directly. **OHealth Unlocker** unlocks those feature gates at runtime via LSPosed and bridges/synthesizes the missing metrics from the real sensor and health data your watch already syncs to OHealth — without modifying or repackaging OHealth.

| | |
|---|---|
| Framework | [LSPosed](https://github.com/LSPosed/LSPosed) (libxposed API 101/102, static scope) |
| Target App | International OHealth `com.heytap.health.international` (tested on `5.1.14`, `versionCode=50114`) |
| Tested Setup | Samsung Galaxy phone + OnePlus Watch 2R (Wear OS) |
| Requirements | Android 8.0+, Root + LSPosed |
| Download | [Latest Release](https://github.com/FoxxoOwO/OHealth-Unlocker/releases/latest) |

## Unlocked Features

### 1. Mind and Body & Daily Achievements
- Unlocks the **Mind and Body** device/card entrypoints, custom goal settings (`WellbeingGoalSettingFragment`), V1 achievement goal types, and achievement reminders while hiding the Watch X2 compatibility banner.
- **Phone-side Stress → Mind & Body Bridge**: Converts watch Stress sync batches (table `1017`) into `PhysicalMentalStatus` (table `1073`) so OHealth's own statistics pipeline populates table `1074` (`Avg wellness`, distribution, and history charts).
- **Daily Achievements Synthesis**: Populates 30 days of `PhysicalMentalAchievement` records (table `1075`) from real watch/OHealth tables — **Steps, Calories, Workout, Activity sessions** (`1002`), **Mind & Body** (`1074`/`1073`), **Sleep duration & bedtime** (`1052`/`1011`), and **Sun exposure** (`1081`) — displaying your live completion ring, medal level, and customizable goals.

### 2. 60s Wellness Overview (V2)
- Enables **60s Wellness Overview V2**, cards, record history (`CardiovascularRecordsActivity`), and the **Measure on watch** flow without requiring Watch X2 or ECG/PWV hardware.
- Synthesizes `AssessmentRecord` (table `1051`, V3) from real watch data:
  - **Heart rate** (`1008`) & 7-day **Resting HR / Sleep benchmark HR** (`1009`)
  - **SpO2** (`1014`)
  - **HRV / Mind & Body** (`1073`/`1074`, fallback `1017`)
  - **Sleep score & 7-day trend** (`1011` `SleepDataStat`, fallback `1052`)
  - **Body info** (height, weight, BMI, age from OHealth user profile)
- Automatically hides unsupported hardware cards (ECG, Vascular health / PWV, Snore monitoring).

### 3. Sun Exposure
- Restores the **Sun exposure** card on the Health tab (`SUNSHINE`) and enables the full **Day / Week** detail screen (`SunshineDetailActivity`, including Vitamin D synthesis estimates and preferred sunlight windows).
- Collects daytime outdoor light exposure in `:SportDaemonService` via the phone ambient light sensor (`Sensor.TYPE_LIGHT`, `>= 1000 lux` between `05:00` and `21:00`) and performs a 7-day backfill of daytime outdoor workouts (`table 1003`) into table `1080`, allowing OHealth's built-in processor to aggregate table `1081`.

### 4. Workout / Running Recommendations (AI Trainer)
- Unlocks the **Fitness → AI Trainer** card and its detail screen on the OnePlus Watch 2R, including *Analyze* and *Refresh*.
- Suppresses the unsupported `feature_availability_info` payload (`sid=4, cid=92`) that the watch firmware rejects, so the card is not disabled again after a sync.
- Retries a transient HeyTap cloud failure (`HTTP 504` / `errorCode=6`) once and stores a successful `AnalyzeResult` locally, so the analysis survives an app restart.
- Replaces the misleading **No analyses** header with **Analysis · HH:mm** when a stored analysis is displayed.
- Note: generating a new analysis still requires the HeyTap cloud; the phone → watch `sendAnalyzeData` ACK can time out on Watch 2R without affecting what the phone displays.

### 5. Live Alerts
- Enables the **Live Alerts** entry in device settings and the notification-forwarding pipeline, so supported notifications (Maps, Bolt, OHealth, …) can be mirrored to the watch.

### 6. Fall Detection
- Unlocks the **Fall Detection** item (`FallDownFragment`) for the Watch 2R.

### 7. World Clock
- Restores the **World Clock** item (`ThirdWorldClock`) in device settings.

## Requirements

1. A rooted Android 8.0+ phone with **LSPosed** installed.
2. International **OHealth** (`com.heytap.health.international`, tested on `5.1.14`) paired with your OnePlus Watch.

## Installation

1. Download `OHealthUnlocker-v1.1.apk` from [Releases](https://github.com/FoxxoOwO/OHealth-Unlocker/releases) and install it.
2. Open **LSPosed Manager** and enable **OHealth Unlocker**.
3. Ensure `com.heytap.health.international` is selected in the module scope *(static scope is configured automatically)*.
4. **Force-stop OHealth** and reopen it — no full device reboot is required.
   - To trigger **60s Wellness Overview** on demand, open **60s Wellness Overview → Measure on watch**.

## Troubleshooting

- **Module not activating**: Verify `com.heytap.health.international` is checked in LSPosed Manager and force-stop OHealth (`Settings → Apps → OHealth → Force stop` or `adb shell am force-stop com.heytap.health.international`).
- **Unsupported OHealth version**: Hooks reflectively target internal obfuscated classes (`com.oplus.aiunit.vision.*`) verified on OHealth `5.1.14` (`versionCode=50114`). If an app update renames those classes, inspect `logcat` for `FAILED` hook entries.
- **Live logcat**:

```bash
adb logcat -s OHealthUnlocker
```

## Building from Source

No Gradle is required — the module compiles directly with JDK 17 and Android SDK (`platforms/android-34` + `build-tools/34.0.0`):

**Windows (PowerShell):**

```powershell
powershell -ExecutionPolicy Bypass -File build.ps1
```

Optional environment variables: `ANDROID_SDK` (defaults to `D:\Android\SDK`) and `JDK17_BIN`.

**Linux / macOS / Git-Bash:**

```bash
./build.sh
```

> Release builds are signed with a locally generated `debug.keystore` (gitignored). Re-sign with your own release key if distributing publicly.

## Disclaimer & License

This project is an independent runtime compatibility module for personal research and interoperability. It is not affiliated with or endorsed by OPPO, OnePlus, or HeyTap.

Licensed under the [MIT License](LICENSE).
