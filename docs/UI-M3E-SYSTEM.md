# c001apk Material 3 Expressive UI

## Theme contract

All supported APIs use `Theme.C001apk -> Platform.Theme.C001apk -> Theme.C001apk.M3E -> Rikka DynamicColors DayNight`. Version-qualified themes add platform flags, never bypass the Expressive layer. User-profile and translucent composer windows inherit the same component defaults; only window/status-bar behavior differs.

Material 1.14.0 Expressive defaults are used for buttons (including tonal/outlined/text/icon), connected groups, FABs, app bars, search bars/views, progress indicators and sliders. The library has no Expressive-specific card/input/sheet styles: use corresponding M3 styles with the app's shared surface shapes rather than inventing unsupported resource names.

## Color and shape roles

- Page: `colorSurface`; cards and toolbar: `colorSurfaceContainer`; supporting text: `colorOnSurfaceVariant`.
- Keep system dynamic color, twenty user accent palettes, light/dark and black overlay. Do not apply a Light dynamic-color overlay globally to the DayNight theme.
- `ui_corner_large` (24dp): card surfaces and their associated ripple masks.
- `ui_corner_extra_large` (28dp): sheets/dialogs. Composer top corners share this token; adjacent input panels stay square at their seam.
- Keep circular avatars, semantic verification/rank colors, over-photo white text and media-specific crop radii unchanged.
- `TextAppearance.C001apk.{Title,Section,Body,Supporting,Label}` are semantic type roles. Preserve user fontScale, single-line constraints and equal-width search sort segments.

## Component usage

Prefer theme attrs instead of fixed legacy M2 styles. Explicit Material buttons/search toolbars must use the matching Expressive variant. Icon-only transparent controls use `IconButton.Standard`, not the filled base `IconButton` style. Dense text inputs use M3 OutlinedBox.Dense.

Do not replace business data mapping, follow/account handlers or system transition preference while restyling. Do not add arbitrary bouncy Activity transitions: window navigation follows the user's existing system/custom preference; components use the Expressive motion tokens.

## Validation

`ExpressiveThemeTest` resolves component defaults for normal/profile/composer themes on API 28, 29 and 31, light and dark, plus black overlay surface/shape checks. Android builds must use GitHub Actions debug; never publish a formal release for UI iteration without explicit user authorization. Visual verification must cover home/drawer, settings/about, search sorts, feed author flight and composer; preserve account data and restore temporary theme selections.

This document specifies the shared UI foundation; specialized data visualizations, media surfaces and compact metadata intentionally keep semantic dimensions instead of applying one indiscriminate radius/font-size replacement.
