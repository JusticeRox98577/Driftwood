# ICC software versions

A reference table of the Fisker Ocean ICC software versions we have seen, and where each one came from.
Add new rows as owners report them. Mark anything not seen on a screen as reported.

## OS release to ICC app

| OS | ICC app string | App version | RC | Platform (system image) | Source |
| --- | --- | --- | --- | --- | --- |
| Early cars | `ICC390021-APK-1.1.21` | 1.1.21 | – | – | owner reports |
| 2.1 | `ICC390047-APK-1.1.47` | 1.1.47 | – | – | Discord list, 2026-12-14 |
| 2.2 | `ICC390C49-APK-1.1.49-RC81` | 1.1.49 | 81 | – | Discord list, 2026-12-14 (older notes: "ICC 1.149 = OS 2.2") |
| 2.2.2 | adds the `ICC49` image | – | – | – | owner reports |
| 2.5 | `ICC390D51-APK-1.1.51-RC193` | 1.1.51 | 193 | – | Discord list, 2026-12-14 (written there as "11.51"); an older report showed `ICC 50-RC154` on 2.5 |
| 2.6 (OV Loop), owner's car | `ICC390D51-APK-1.1.51-RC193` | 1.1.51 | 193 | `R9.4.6`, built Dec 2025 | owner's Debug Menu, 2026-12-05 |

## Platform releases seen

| Platform | Where seen |
| --- | --- |
| `R9.3.1` | another owner's car |
| `R9.3.7` | another owner's car |
| `R9.4.6` | owner's car (OS 2.6) |

## Reading the app string

`ICC390` + a letter + two digits, then `-APK-` + the app version, then `-RC` + the release candidate.

- The letter grows with major releases: none (2.1), `C` (2.2), `D` (2.5 and 2.6). This is a pattern, not confirmed.
- The two digits match the app's patch number: 47 → 1.1.47, 49 → 1.1.49, 51 → 1.1.51.
- 2.5 and 2.6 both show app 1.1.51 RC193, so OV Loop's 2.6 may keep the 2.5 app and change other parts.
  The older RC154 report for 2.5 may be an earlier 2.5 build. Both are unconfirmed.

## Open questions

- The platform (`R9.x`) number for each OS release, especially 2.1, 2.2 and 2.5.
- The app strings for 2.2.3, 2.5.2, 2.6.1 and 2.7.
- Whether RC154 and RC193 are two different 2.5 builds.
