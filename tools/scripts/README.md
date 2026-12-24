# Repository build & device scripts (authoritative)

This directory is the **single source of truth** for local build/test/device wrappers:
`g.bat`, `gate4.bat`, `gate-device.bat`, `adb.bat`, `adb5554.ps1`, `restore.bat`,
`shot.bat`, `launch.bat`, `start_p6.bat`, `prune-artifacts.ps1`, `build-test-index.ps1`.

`../verify.bat` is the focused entry for `compile` / `guards` / `test` / `all` and always propagates
Gradle failure exit codes (`Invoke-Gate.ps1` strips literal surrounding quotes from `-File` args).

- All scripts are machine-independent (resolve SDK/JDK from environment variables or `local.properties`).
- `app/build/` only holds thin forwarder `.bat` files that delegate to this directory.
- `restore.bat` re-creates missing forwarders after Gradle `:app:clean` wipes `app/build/`.
- Hard rules: device tests only via `gate-device.bat` (pins `emulator-5554`); full gate serially via `gate4.bat`.
