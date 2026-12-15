# GoldMC architecture notes

## Principles
- Original launcher code; no PojavLauncher source or binaries are included.
- Keep Android UI separate from game execution.
- Detect hardware rather than assuming a single chipset.
- Treat every runtime/native component as ABI- and API-specific.
- Never report a game as launchable until runtime, bootstrap and renderer checks pass.

## Planned modules
- `launcher-ui`: Compose screens, profiles and settings.
- `device`: Android API, ABI, memory and graphics capability discovery.
- `runtime`: Java runtime acquisition, validation and process lifecycle.
- `game-installer`: version metadata, libraries, assets and client files.
- `auth`: official account sign-in and token storage using Android Keystore-backed storage.
- `graphics`: native renderer/translation backend and surface lifecycle.
- `input`: touch layouts, keyboard, mouse and controller mappings.

The current milestone contains `device`, the UI shell and the `runtime` contract only.
