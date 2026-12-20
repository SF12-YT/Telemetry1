# Telemetry1

An Android app for exploring historical Formula 1 car telemetry.

## First build

The first version is a native Kotlin + Jetpack Compose Android app. It lets you choose a season, meeting, session, driver and lap, then plots speed, throttle and RPM while showing brake, gear and DRS samples.

### Data coverage

The initial app uses the free historical [OpenF1 API](https://openf1.org/docs/), which documents historical sessions from 2023 onwards. OpenF1 is an unofficial community project and is not affiliated with Formula 1 or its rights holders. This first build is therefore **2023 onward**, not all F1 history.

[FastF1](https://docs.fastf1.dev/) documents car telemetry from 2018 onwards. A later data-provider integration can extend the app's coverage to 2018–2022; older seasons have results and schedules available through other datasets, but not equivalent public car telemetry.

## Build

Open this repository in Android Studio, or build the debug APK with Gradle:

```bash
gradle assembleDebug
```

The GitHub Actions workflow builds the debug APK on pushes, pull requests and manual runs. Download it from the workflow run's **Artifacts** section.

## Privacy

Telemetry1 does not require an account and does not collect location, contacts or analytics. It requests historical data from OpenF1 when you browse sessions and laps.

## Disclaimer

Telemetry1 is an independent, unofficial project for data exploration. Formula 1 and related marks belong to their respective owners.