file: /sec/root/mcp-agent/GoldMC-work/docs/ARCHITECTURE.md
lines 1-30 of 30

# GoldMC architecture and milestones

## Principles
- Original launcher implementation; no PojavLauncher source or binaries.
- User supplies an existing Minecraft version folder. GoldMC does not install/download game files.
- Android Storage Access Framework grants persisted access to user-selected files.
- Keep UI, file discovery, authentication, runtime, renderer and input layers separate.
- Every native component is ABI/API-specific; never claim compatibility without device testing.
- Never report a game as launchable until authentication/entitlement, required local files, Java runtime, bootstrap and renderer checks pass.

## Current source modules
- `MainActivity`: Compose launcher, imported-version UI and memory target control.
- `GameDirectoryManager`: persisted document-tree access and existing version-folder scan.
- `DeviceCapabilities`: Android API, ABI and memory discovery.
- `AndroidJavaRuntimeManager`: generic HTTPS/SHA-256 verified runtime archive installer foundation.
- `GameRuntime`: execution contract; launch implementation remains pending.

## Remaining engine work
1. Select and validate a redistributable Android/Bionic Java runtime per supported ABI.
2. Implement VM invocation, process lifecycle, stdout/stderr and exit handling.
3. Add Microsoft OAuth/ Xbox/XSTS/Minecraft Services authentication with a registered client ID and secure token storage.
4. Inspect imported version JSON and local libraries/assets only; report missing dependencies rather than downloading them.
5. Integrate an Android graphics translation backend and surface lifecycle.
6. Add configurable touch layouts, keyboard/mouse and gamepad event mapping.
7. Detect supported mod loaders and load locally supplied mods without downloading game files.
8. Apply safe memory limits, renderer presets, diagnostics and crash reports.

## Current limitation
The project is not yet capable of launching Minecraft. The folder scanner is a file-discovery milestone, not a game bootstrapper.