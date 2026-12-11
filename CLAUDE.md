# lesser.evil

An Android Device Owner app for parental controls (`app/`), and its iPhone side in two forms:
an app that applies the same profiles through Screen Time, with no wipe (`ios/app`), and a server
that applies them through Apple MDM, for supervised devices (`ios/server`, `ios/deploy`).

## Keeping the iPhone side in step

Both iPhone forms have to follow every Android change to restrictions, profiles, their rules or
their strings. After changing anything in `app/src/main/java/lesser/evil/` that touches
`UserRestrictionsRepository.kt`, `PolicyGateway.kt` (`BlockKind`, `DeviceState`), `Profiles.kt`,
or the strings the profile screens use, run from `ios/server`:

```sh
go generate ./... && go test ./...
```

These tests cover the app too (`ios/server/appparity` reads its Swift sources). A failing test
names the server or app file to change. The app has no compiler here; the "iOS app" workflow
builds it on macOS, so check that run after changing `ios/app`. `ios/PORTING.md` maps each Android change to its
place on the server, and lists the behaviour no test can catch, which has to be ported by hand.
