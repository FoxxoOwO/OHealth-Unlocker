# Changelog

All notable changes to OHealth Unlocker are documented here.

## [1.1] - 2026-12-04

### Added
- **Workout / Running Recommendations (AI Trainer)**: unlocks the Fitness card and detail screen for OnePlus Watch 2R; suppresses the unsupported `feature_availability_info` payload (`sid=4, cid=92`).
- **AI Trainer retry and local cache**: one retry on a transient `HTTP 504`, successful `AnalyzeResult` persisted locally, and the **No analyses** header replaced with **Analysis · HH:mm**.
- **Live Alerts**: device-settings entry and notification-forwarding pipeline.
- **Fall Detection** item for the Watch 2R.
- **World Clock** item (`ThirdWorldClock`) in device settings.

### Changed
- README now documents the new unlocked features.
- Version bumped to `1.1` (`versionCode=2`).

## [1.0] - 2026-12-03

### Added
- Mind and Body & Daily Achievements (30-day synthesis, stress bridge).
- 60s Wellness Overview (V2) with `AssessmentRecord` synthesis.
- Sun Exposure card, detail screen, and ambient-light collector.
