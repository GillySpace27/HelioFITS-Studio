# Adding a theme

HelioFITS Studio has three kinds of theme. Code: `src/org/helioviewer/jhv/app/Theme.java`.

| Kind | Where it lives | Who sees it | Editable in the app |
|---|---|---|---|
| Table built-in | `BUILT_IN` in `Theme.java` (Sunset Dark, Sunset Light, Classic Dark, Classic Light) | everyone | no |
| Bundled | `resources/themes/bundled.json`, shipped in the jar | everyone | no (listed with the built-ins) |
| User | `~/HFStudio/Settings/themes.json` | that one install | yes |

A bundled theme is the developer's way to add a theme. It is a set of colour overrides on one
of the four table built-ins, so it only states what differs.

## Steps

1. In Studio, open Managers > Theme Manager (or View > Theme > Customize Themes...). Start from
   one of the built-ins, change colours until it looks right, and give it its name.
2. Press **Copy as built-in**. The entry goes to the clipboard with its `user-` prefix dropped.
3. Paste it into the `"themes"` list in `resources/themes/bundled.json`.
4. Run `ThemeContrastCheck` and `ThemeBundledCheck` (or `ant test`), then rebuild.

Or write the entry by hand. The shape:

```json
{
  "id": "midnight-garden",
  "name": "Midnight Garden",
  "base": "sunset-dark",
  "colors": { "HeaderFill": "#267D52", "ChildHeaderFill": "#3B775D", "HeaderTextStrong": "#FFD18C" }
}
```

- `id`: lowercase, unique, never starting with `user-`; an id already used by a table built-in
  or an earlier bundled entry is skipped.
- `base`: the id of a table built-in; it decides dark or light and supplies every colour the
  entry does not state.
- `colors`: keys are `Theme.Token` names (`Background`, `Foreground`, `Accent`, `Component`,
  `Separator`, `HeaderFill`, `HeaderText`, `HeaderTextStrong`, `ChildHeaderFill`, the
  `Timeline*` tokens and the `Driver*` tokens); values are `#RRGGBB`. Theme Manager shows what
  each token paints.

## Contrast

`ThemeContrastCheck` holds every table and bundled theme to the same ratios: section header on
the panel 3:1, header text on it 4.5:1, strong header text 3.5:1, separator 3:1, body text
4.5:1. A bundled theme that misses one on purpose goes in `WAIVED` in that check with its
reason; the shortfall is then printed as `waived:` instead of failing.
