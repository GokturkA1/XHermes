# XHMP v1 — XHermes Management Protocol Specification

XHMP v1 is a JSON-RPC 2.0 protocol over WebSocket connecting **Android Devices** (`role: "device"`) and **Management Clients** (`role: "client"`, such as Web Studio, VS Code, or MCP) through `XHermes-Remote-Server`.

Canonical TypeScript types and Zod schemas are exported from `xhermes-remote-server/protocol`.

## Transport & Endpoints

- Device WebSocket: `/ws/device` (enforces `role: "device"`)
- Client WebSocket: `/ws/client` (enforces `role: "client"`)
- Universal WebSocket: `/ws` (role negotiated in `session.hello`)
- Framing: UTF-8 JSON-RPC 2.0 text frames, `perMessageDeflate: false`, max payload 64 MB.
- Handshake: Peers must complete `session.hello` with a valid Bearer/auth token within 10 seconds or the socket is closed with code `4003`.

## Error Codes

| Code | Name | Meaning |
|---|---|---|
| `-32700` | `PARSE_ERROR` | Invalid JSON payload |
| `-32600` | `INVALID_REQUEST` | Invalid JSON-RPC 2.0 envelope |
| `-32601` | `METHOD_NOT_FOUND` | Unknown RPC method |
| `-32602` | `INVALID_PARAMS` | Invalid parameters or role mismatch |
| `-32603` | `INTERNAL_ERROR` | Unhandled server or device error |
| `-32001` | `UNAUTHORIZED` | Invalid authentication token |
| `-32002` | `NOT_AUTHENTICATED` | Request sent before `session.hello` |
| `-32010` | `DEVICE_NOT_FOUND` | No connected device or ambiguous `deviceId` |
| `-32011` | `DEVICE_OFFLINE` | Target device disconnected |
| `-32012` | `RPC_TIMEOUT` | Device did not reply within timeout |
| `-32020` | `UNSUPPORTED_CAPABILITY` | Device does not support requested capability |

## Hub-Handled RPC Methods

- `session.hello` — Authenticate peer and declare capabilities (`scripts.crud`, `configs.crud`, `libs.crud`, `libs.symbols`, `bundles.crud`, `apps.list`, `apps.restart`, `apps.forceStop`, `logs.subscribe`, `repl.eval`, `frida.control`, `backup.export`, `backup.import`, `status.read`, `daemon.privileged`).
- `session.ping` — Heartbeat check returning `{ pong: true, ts }`.
- `devices.list` — List connected Android devices (`{ devices: DeviceSummary[] }`).
- `devices.info` — Get metadata for a specific `deviceId`.

## Device-Forwarded RPC Methods

All client requests include an optional `params.deviceId` (required when multiple devices are connected).

- **Status:** `status.read`
- **Scripts:** `scripts.list`, `scripts.get`, `scripts.upsert`, `scripts.delete`
- **Target App Configs:** `configs.list`, `configs.get`, `configs.upsert`, `configs.delete`, `configs.toggle`
- **Dynamic Libraries (.so):** `libs.list`, `libs.symbols`, `libs.upload`, `libs.upsert`, `libs.delete`
- **Bundle Modules (.xhermes):** `bundles.list`, `bundles.install`, `bundles.toggle`, `bundles.setOptions`, `bundles.delete`
- **Apps & Process Control:** `apps.list`, `apps.hooked`, `apps.restart`, `apps.forceStop`
- **Frida Gadget:** `frida.status`, `frida.configure`
- **Live Logs:** `logs.start` (`{ packageFilter? }`), `logs.stop`, `logs.recent` (`{ limit? }`)
- **Live Hermes REPL:** `repl.eval` (`{ packageName, code, timeoutMs? }`)
- **Backup & Restore:** `backup.export`, `backup.import`

## Notifications (Events)

- Hub-emitted: `devices.connected`, `devices.disconnected`
- Device-relayed (hub attaches `deviceId`): `logs.entry`, `scripts.changed`, `configs.changed`, `libs.changed`, `bundles.changed`, `apps.hookedChanged`
