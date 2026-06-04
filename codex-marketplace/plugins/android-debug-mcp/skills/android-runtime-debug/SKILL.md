---
name: android-runtime-debug
description: Use when debugging Android debuggable apps at runtime with Java/Kotlin line breakpoints, Android screen snapshots, UIAutomator trees, structured adb actions, JDWP/JDI attach, and scoped variable reads through the android-debug MCP server.
metadata:
  short-description: Debug Android apps with MCP breakpoints
---

# Android Runtime Debug

Use the `android-debug` MCP server for runtime Java/Kotlin debugging of Android debuggable apps.

## Required Inputs

Ask for missing values only if they cannot be inferred:

- `packageName`: required for attach and launch.
- `deviceSerial`: optional when only one adb device is connected.
- `processName`: optional when the debuggable process differs from `packageName`; default to `packageName`.
- `projectRoot`: optional but useful for source lookup and line breakpoint discovery.
- A bug goal or hypothesis.

## Workflow

1. Call `device_list`.
2. Call `screen_snapshot(includeScreenshot=true, includeUiTree=true)` to understand current UI state.
3. Resolve `packageName`, optional `processName`, and optional `projectRoot`.
4. Use `source_resolve` for stack/JDI class names when choosing or validating source files and line numbers.
5. Read source under the resolved project root to choose precise class + line breakpoints.
6. Call `debug_attach(packageName, processName?, deviceSerial?)`.
7. Set focused Java/Kotlin class + line breakpoints with `debug_set_breakpoint`.
8. Drive the app only through `action_execute` actions.
9. Call `debug_wait_event(timeoutMs=15000, includeLocals=false, includeScreen=true)`.
10. When a breakpoint hits, inspect `stack`, `frameId`, `thisType`, and `localNames`.
11. Read variables with `debug_read_variables`; use `autoResolveFrame=true` for Kotlin suspend/lambda/inline frames.
12. Always call `debug_resume` before continuing after a breakpoint hit.
13. Breakpoint hits are recorded automatically; call `debug_breakpoint_results` when the user asks for breakpoint evidence, per-line values, or execution order.
14. For multi-hit traces that would otherwise require repeated wait/read/resume loops, prefer a short one-off `debug_run_plan`.
15. Use `timeline_export(sessionId, includeHtml=true)` when the user needs durable runtime evidence.
16. Always call `debug_detach` when the debugging session ends.

## Breakpoint Evidence

The MCP server automatically records each breakpoint hit in the session. To make the record useful, read small explicit variables before resuming; those reads attach to the active hit.

Records are grouped by `displayKey`, formatted as `File.kt:L123`, and each hit also includes `canonicalKey`, stack metadata, optional screen evidence, variable reads, snapshot ids, `planId`, and resume outcomes. `breakpointOrder` is the global hit order across all lines.

## Server-Side Debug Plans

Use `debug_run_plan` for short, one-off runtime investigations where the agent already knows the breakpoint sites and variable paths to collect. Do not treat plans as reusable recipes; generate them for the current question and let the MCP server execute the tight loop locally.

While a plan is running, mutating tools such as `debug_wait_event`, `debug_set_breakpoint`, `debug_clear_breakpoint`, `debug_resume`, and session-scoped `action_execute` are intentionally blocked with `vm_in_plan`; use `debug_abort_plan` or `debug_pause_plan` first.

## Device Actions

Use high-level actions before falling back to raw coordinates. They keep the action trace readable and return matched UI node/bounds evidence when applicable.

```json
{"action": {"type": "pull_to_refresh"}}
{"action": {"type": "tap_text", "text": "Refresh", "match": "exact"}}
{"action": {"type": "tap_content_desc", "contentDescription": "Back"}}
{"action": {"type": "scroll_to_text", "text": "Load more", "direction": "down", "maxSwipes": 8}}
{"action": {"type": "tap_bounds", "bounds": {"left": 10, "top": 20, "right": 180, "bottom": 88}}}
```

## Variable Reads

Prefer small, explicit paths:

```text
this
this.someField
this.someArray[0].name
localName
localName.someField
```

Use conservative limits unless the user asks for deeper object inspection:

```json
{
  "maxDepth": 1,
  "maxFields": 20,
  "maxArrayItems": 20,
  "maxStringLength": 1000
}
```

For Kotlin suspend/lambda/inline frames, enable cross-frame resolution:

```json
{
  "autoResolveFrame": true,
  "frameSearchLimit": 20,
  "paths": ["request", "this.state"]
}
```

## Safety Rules

- Java/Kotlin layer only; do not attempt native or C++ debugging.
- Do not mutate variables.
- Do not invoke arbitrary app methods.
- Do not run arbitrary `adb shell`; use `action_execute`.
- Do not leave the app suspended. Resume or detach before stopping.
- If the MCP tools are unavailable, say the Android Debug MCP plugin/server is not installed or not active; do not pretend runtime evidence was collected.
