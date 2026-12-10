# lesser.evil

An Android Device Owner app for parental controls (`app/`), and its iPhone side: a server that
applies the same profiles through Apple MDM (`ios/`).

## Keeping the iPhone side in step

The iPhone side has to follow every Android change to restrictions, profiles, their rules or
their strings. After changing anything in `app/src/main/java/lesser/evil/` that touches
`UserRestrictionsRepository.kt`, `PolicyGateway.kt` (`BlockKind`, `DeviceState`), `Profiles.kt`,
or the strings the profile screens use, run from `ios/server`:

```sh
go generate ./... && go test ./...
```

A failing test names the server file to change. `ios/PORTING.md` maps each Android change to its
place on the server, and lists the behaviour no test can catch, which has to be ported by hand.
