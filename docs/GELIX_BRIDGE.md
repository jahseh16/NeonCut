# Gelix bridge (control protocol v1)

Lets a paired app (Gelix) inspect and edit the project open in the editor and render frames.

- **Transport:** `ContentResolver.call(content://<applicationId>.bridge, method, null, extras)`.
- **Pairing:** the other app starts `app.absentmotion.bridge.BridgePairActivity` with `startActivityForResult`
  (action `app.absentmotion.bridge.PAIR`). The user confirms in a dialog; the result carries `token`.
  The editor stores only the SHA-256 of the token, keyed by the caller's package name.
- **Auth on every call:** caller package (from Binder) must be paired **and** `extras.token` must match.
- **Scope:** only the project open in `MainActivity`; edits go through `ToolProject.commit` (one undo step).
  No file access except read-only rendered frames, no network.

| method      | extras                       | reply                                                   |
|-------------|------------------------------|---------------------------------------------------------|
| `ping`      | -                            | `version`, `editorOpen`, `project`                      |
| `info`      | -                            | `json` (id, name, width, height, fps, durationMs, timeMs) |
| `layers`    | -                            | `json` (array of layers as in the Tools API)            |
| `add_media` | `uris[]`, `at_ms?`           | `added` (png/jpg/webp images and video; no audio/gif)   |
| `set_keys`  | `json` `[{layer, property, keys:[{ms, v:[..]}]}]` | `changes`                  |
| `frame`     | `ms?`, `max_side?` (<=2048)  | `uri` (`content://.../frames/x.png?t=<token>`), `ms`    |

Every reply has `ok`; on failure `ok=false` and `error`.

Not yet implemented: export (`Exporter`/`ExportService`), audio, undo/redo, effects and text editing.
