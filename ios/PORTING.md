# Porting Android changes to the iPhone side

The Android app enforces restrictions itself, as Device Owner. The iPhone side cannot: its
server (`ios/server`) turns the same profiles into Apple configuration profiles and sends them
through NanoMDM. The two share concepts, not code. The server's tests read the Android sources
and fail whenever the two drift apart, so a change on Android cannot be forgotten on iPhone.

Run them from `ios/server`:

```sh
go test ./...
```

CI runs them on every change to `app/src/main` or `ios/` (`.github/workflows/ios-server.yml`).

## What is checked, and where to make the change

| You changed on Android | Test that fails | Change on the server |
|---|---|---|
| Added a restriction to `UserRestrictionsRepository.kt` | `restrictions.TestEveryAndroidRestrictionIsDecided` | Add it to `restrictions/catalog.go`: the Apple keys that do the same (`Settings`), or `Inherent` / `Unsupported` with the reason. Add the reason's Hebrew to `restrictions/hebrew.go`. If the constant is new to Android, add its value to `restrictions/data/android-user-restrictions.txt`. |
| Added a `DeviceState` or `BlockKind` (`PolicyGateway.kt`) | `TestEveryDeviceStateIsDecided` / `TestEveryBlockKindIsDecided` | `DeviceStates` / `BlockKinds` in `restrictions/catalog.go` |
| Changed `EndRule`, `EndAction`, `ActivationSource` or `ProfileTemplate` (`Profiles.kt`) | `model.TestEnumsMatchAndroid` | `model/model.go`, then the rule functions (`CanEnd`, `CanAddTime`) and the pages (`api/web/app.js`) |
| Changed a template's restrictions | `model.TestTemplatesMatchAndroid` | `TemplateRestrictions` in `model/model.go` |
| Changed strings the profile screens use (`strings.xml`) | `texts.TestUpToDate` | Run `go generate ./...` in `ios/server` |

Each test's message names the file to change.

`TestSettingsMatchAppleSchema` checks every Apple key the catalog uses against Apple's own
schema (`restrictions/data/com.apple.applicationaccess.yaml`, from
github.com/apple/device-management): the key exists for iOS, was not removed, and is a boolean
whose value blocks. Whether a key needs a supervised device is read from that schema, never
typed by hand. To pick up new Apple keys, replace the YAML with the current release.

## Behaviour that has no test

Some changes can't be detected by comparing sources. Port these by hand:

- **The rules of a profile** (`ProfileManager` in `Profiles.kt` → `engine/engine.go` and
  `model/model.go`). The Go tests (`engine_test.go`, `model_test.go`) cover the same scenarios as
  the Android harness; add a case to both when a rule changes.
- **Who may change a block** (`PolicyGateway.denialFor` → `SetProfileBlock`, `LiftGeneral` in
  `engine/engine.go`).
- **Features that need code running on the phone**: warnings before the end, the ongoing
  countdown notification, daily app limits. MDM cannot do these. They are listed as missing in
  `ios/README.md` until there is an iPhone app (Screen Time API).

## Layout

```
ios/
  server/
    restrictions/  Android restriction → Apple payload keys, checked against Apple's schema
    model/         profiles and their rules, mirroring Profiles.kt
    engine/        per-device state; works out and sends what each iPhone should have installed
    mdm/           configuration profiles, MDM commands, the NanoMDM client and webhook events
    texts/         the Android app's own strings, generated into texts/data/texts.json
    api/           HTTP API, the web pages (api/web), shortcut links, the webhook
    cmd/server     the program
  deploy/          docker compose: Caddy, the server, NanoMDM and SCEP
```
