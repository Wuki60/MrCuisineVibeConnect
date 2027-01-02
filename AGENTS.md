# AGENTS.md

## Installing Toque on a Monsieur Cuisine

If the user asks for help installing, rooting or restoring Toque on a physical robot, read
[docs/AGENT-INSTALLATION.md](docs/AGENT-INSTALLATION.md) in full and follow its procedure before
taking any installation-related action. For ordinary development tasks, skip that guide.

## Working on the code

`core/` is pure Kotlin (no Android) and
holds the protocol, the safety rules, the controller and the recipe parsing; `app/` is the Android
app (minSdk 23, no AndroidX, views built in code). Run `gradlew :core:test` (unit tests, including a
check that every interface text has an English translation in `app/src/main/assets/lang/en.json`)
and `gradlew :app:assembleRelease` (the Smart's APK: `gradlew :app:assembleRelease -PtoqueSmart=true`).
After a change to the scripts in `tools\`, run
`powershell -ExecutionPolicy Bypass -File tools\setup\test-setup.ps1`: it exercises the setup steps
against small images and a fake robot, with no robot, cable or download.
Each robot has a profile in `core/.../robot/Robots.kt` (serial port, protocol, programs,
temperatures, Lidl recipe type) and its own codec (`ConnectCodec`, `SmartCodec`). Interface texts are
written in French and wrapped in `tr(...)`.
Motor safety rules live in `core/.../machine/Safety.kt` and are enforced by `MachineController`:
keep them strict, and add a test in `ControllerTest` for any behaviour change.
The robot side of Toque Compagnon (pairing, the local server for paired phones) is in
`core/.../companion/` and `app/.../companion/`; its contract is `docs/COMPANION.md`. The phone app
(github.com/Wuki60/ToqueCompagnon) holds an exact copy of `core/`: change `core/` here only, list
every change to the protocol, the wire classes or the API, and prefer adding a field to changing one
(an older phone or robot must keep working). Every command from a phone goes through
`MachineController`, with the same checks as a press on the screen.
