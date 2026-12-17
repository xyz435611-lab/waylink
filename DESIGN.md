---
name: Waylink
description: Privacy-first desktop messenger with quiet charcoal surfaces, crisp violet actions, and live green presence signals.
colors:
  signal-violet: "#6415D5"
  signal-violet-hover: "#7429E0"
  signal-violet-soft: "#EDE9FE"
  signal-green: "#27E85A"
  presence-green: "#16A34A"
  obsidian-canvas: "#0E1015"
  graphite-surface: "#181920"
  slate-recess: "#121318"
  violet-selected: "#28233D"
  hairline-dark: "#262833"
  forest-bubble: "#1B3B2B"
  slate-bubble: "#1E2029"
  ink-light: "#F5F5F7"
  muted-ash: "#8E92A4"
  paper-surface: "#FFFFFF"
  cloud-recess: "#F4F4F5"
  mist-canvas: "#E6EDF3"
  mint-bubble: "#E1FEC6"
  hairline-light: "#E4E4E7"
  ink-dark: "#111111"
  muted-slate: "#52525B"
  crimson-alert: "#FF453A"
typography:
  display:
    fontFamily: "Segoe UI, SF Pro Text, Helvetica Neue, Arial, sans-serif"
    fontSize: "22px"
    fontWeight: 700
    lineHeight: 1.25
  headline:
    fontFamily: "Segoe UI, SF Pro Text, Helvetica Neue, Arial, sans-serif"
    fontSize: "17px"
    fontWeight: 700
    lineHeight: 1.3
  title:
    fontFamily: "Segoe UI, SF Pro Text, Helvetica Neue, Arial, sans-serif"
    fontSize: "14px"
    fontWeight: 700
    lineHeight: 1.35
  body:
    fontFamily: "Segoe UI, SF Pro Text, Helvetica Neue, Arial, sans-serif"
    fontSize: "14px"
    fontWeight: 400
    lineHeight: 1.4
  label:
    fontFamily: "Segoe UI, SF Pro Text, Helvetica Neue, Arial, sans-serif"
    fontSize: "12px"
    fontWeight: 700
    lineHeight: 1.3
  caption:
    fontFamily: "Segoe UI, SF Pro Text, Helvetica Neue, Arial, sans-serif"
    fontSize: "11px"
    fontWeight: 400
    lineHeight: 1.25
rounded:
  sm: "6px"
  md: "8px"
  lg: "12px"
  bubble: "14px"
spacing:
  xs: "4px"
  sm: "8px"
  md: "12px"
  lg: "16px"
  xl: "24px"
components:
  button-primary:
    backgroundColor: "{colors.signal-violet}"
    textColor: "{colors.paper-surface}"
    typography: "{typography.title}"
    rounded: "{rounded.md}"
    padding: "11px 18px"
  button-primary-hover:
    backgroundColor: "{colors.signal-violet-hover}"
    textColor: "{colors.paper-surface}"
  button-secondary-dark:
    backgroundColor: "{colors.slate-bubble}"
    textColor: "{colors.signal-green}"
    typography: "{typography.title}"
    rounded: "{rounded.md}"
    padding: "8px 14px"
  button-secondary-light:
    backgroundColor: "{colors.signal-violet-soft}"
    textColor: "{colors.signal-violet}"
    typography: "{typography.title}"
    rounded: "{rounded.md}"
    padding: "8px 14px"
  input-auth:
    backgroundColor: "{colors.slate-recess}"
    textColor: "{colors.ink-light}"
    typography: "{typography.body}"
    rounded: "{rounded.md}"
    padding: "11px 14px"
  bubble-out-dark:
    backgroundColor: "{colors.forest-bubble}"
    textColor: "{colors.ink-light}"
    typography: "{typography.body}"
    rounded: "{rounded.bubble}"
    padding: "8px 12px"
---

# Design System: Waylink

## Overview

**Creative North Star: "The Night-Signal Studio"**

Waylink is a calm, dark-first desktop messaging studio where conversation leads and chrome recedes. Charcoal tonal strata and crisp `1px` borders create structure without heavy shadows, glassmorphism, or decorative gradients. Signal Violet anchors primary intent and selection; Signal Green marks live presence, active navigation, and focus rings—mirroring cleanly into Light mode with paper surfaces and mint outgoing bubbles.

**Key Characteristics:**
- Dark-default tonal strata separated by `1px` hairline borders.
- Dual-accent grammar: Violet for action/selection, Green for live presence/confirmation.
- Restrained desktop radii (`6px`–`14px`) with no decorative gradients or nested card clutter.
- Full dual-theme parity across views, dialogs, 6-box verification inputs, SVG switches, and password eye toggles.

## Colors

Charcoal neutrals anchor dark mode, paper/mist neutrals anchor light mode, and two accents separate actions from live status.

### Primary
- **Signal Violet** (`#6415D5`), **Hover** (`#7429E0`), **Soft** (`#EDE9FE`): Primary buttons, unread badges, light-mode links/secondary fills, and light-mode tagline.

### Secondary
- **Signal Green** (`#27E85A`) & **Presence Green** (`#16A34A`): Dark-mode active nav, focused input borders, active switches, `"link"` wordmark, and dual-theme online status labels.

### Neutral
- **Dark strata:** Obsidian Canvas (`#0E1015`), Graphite Surface (`#181920`), Slate Recess (`#121318`), Violet Selected (`#28233D`), Hairline Dark (`#262833`), Forest/Slate Bubbles (`#1B3B2B` / `#1E2029`), Ink Light (`#F5F5F7`), Muted Ash (`#8E92A4`).
- **Light strata:** Paper Surface (`#FFFFFF`), Cloud Recess (`#F4F4F5`), Mist Canvas (`#E6EDF3`), Mint Bubble (`#E1FEC6`), Hairline Light (`#E4E4E7`), Ink Dark (`#111111`), Muted Slate (`#52525B`).
- **Status:** Crimson Alert (`#FF453A` dark / `#FF3B30` light) for destructive actions and validation errors.

### Named Rules
**The Solid Action Rule.** Primary buttons use solid Signal Violet (`#6415D5`) with white text rather than gradients, preserving `>= 4.5:1` contrast.
**The Dual-Theme Ink Rule.** Never hardcode `#F5F5F7` or `#111111` on dual-theme controls; every input, combo-box cell, dialog, and icon switches ink with `.dark-theme` / `.light-auth`.

## Typography

**Display / Body / Label Fonts:** `"Segoe UI", "SF Pro Text", "Helvetica Neue", Arial, sans-serif` — single Windows-native sans stack matching `TextField` caret metrics 1-to-1 with inline Noto Emoji overlays.

### Hierarchy
- **Display** (`22px` Bold / `1.25`): Auth titles and Profile full-name headers.
- **Headline** (`17px` Bold / `1.3`): Split-pane headers and active peer names.
- **Title** (`14px` Bold / `1.35`): Row titles, primary buttons, and section headers.
- **Body** (`14px` Regular / `1.4`): Chat bubbles, composer input, auth fields, and settings rows.
- **Label** (`12px` Bold / `1.3`): Top field labels and online/offline header status (`12px` regular).
- **Caption** (`11px` Regular / `1.25`): Timestamps (`10px`–`11px`), unread badges, and bottom nav labels.

## Layout

Split-pane desktop `BorderPane`: `310px` sidebar (`270px` min), flexible right conversation/detail canvas, and 4-tab bottom nav (`Chat`, `Contacts`, `Settings`, `Profile`). Auth uses centered `400px`–`450px` cards. Spacing uses a `4 / 8 / 12 / 16 / 24px` scale.

## Elevation & Depth

Flat tonal layering with `1px` hairline borders and zero shadow on workspace panels.

**Shadow Vocabulary:**
- **Floating Card (Dark):** `dropshadow(gaussian, rgba(0, 0, 0, 0.14), 10, 0, 0, 2)` — auth cards and emoji popup.
- **Floating Card (Light):** `dropshadow(gaussian, rgba(0, 0, 0, 0.08), 8, 0, 0, 2)` — light auth cards.
- **Bubble Grounding:** `dropshadow(gaussian, rgba(0, 0, 0, 0.05), 4, 0, 0, 1)` — message bubbles.

### Named Rules
**The Single-Layer Elevation Rule.** Workspace panels rely on tonal steps and `1px` borders with zero shadow; floating cards and popovers cap blur at `8px`–`10px`.

## Shapes

Compact elements and tinted reply quotes use `6px` (full `1px` border, no one-sided bar); buttons, icon buttons, inputs, and dialogs use `8px`; search boxes, 6-box verification tiles, and emoji popup use `10px`; auth cards and composer wrap use `12px`; chat bubbles use asymmetric `14px` tails (`14 14 14 4` in / `14 14 4 14` out).

## Components

- **Primary & Secondary Buttons (`.primary-btn`, `.secondary-btn`):** Solid `#6415D5` (`#7429E0` hover, `#FFFFFF` text) and quiet `#22242E`/`#27E85A` (dark) or `#EDE9FE`/`#6415D5` (light), `8px` radius.
- **Auth & Password Inputs (`.login-field`):** Top-labeled inputs with `1.5px` `#27E85A` focus border and theme-matched show/hide password eye toggle.
- **6-Box Verification (`VerifyEmailView`):** Six `46×52px` digit tiles with white border/text/caret in dark mode (dark in light mode), turning `#FF453A` with `"Invalid code"` on error.
- **Chat Bubbles & Emoji Composer (`ChatView`, `EmojiUtil`):** Uniform `16px` full-color Noto Emojis aligned with selectable text and cursor-matched composer cells.
- **Toggle Switch (`ToggleSwitch`), Emoji Picker (`EmojiPicker`), Bottom Nav (`.bottom-nav`):** Custom `48×24px` SVG switches, borderless `12×8` emoji popup, and `1px`-bordered 4-tab dock with real unread counts.

## Do's and Don'ts

### Do:
- **Do** use solid `#6415D5` for `.primary-btn` and reserve `#27E85A` / `#16A34A` for presence, active states, and focus rings.
- **Do** verify dark and light contrast on every custom control, dialog (`ThemeHelper.styleDialog`), combo-box cell, and icon.
- **Do** merge related preferences into one `.card-group` separated by a `Separator`.
- **Do** render emojis via `EmojiUtil` (`noto_emojis.zip`) at uniform `16px` scale with matched `Segoe UI 14px` composer metrics.
- **Do** hide blocked users from Recent Chats and Contacts so they are managed solely in **Settings → Blocked Users**.

### Don't:
- **Don't** apply purple-to-green gradients to buttons/text or place white text directly over `#27E85A`.
- **Don't** use dramatic shadows (`24px+` blur), glassmorphism, or `20px+` pill radii on inputs and icon buttons.
- **Don't** use one-sided accent bars on rounded containers (use a full `1px` border and subtle tint instead).
- **Don't** nest cards inside cards or add eyebrow labels, middle-dot separators (`•`), or decorative badges.
- **Don't** substitute monochrome Unicode glyphs where full-color Noto Emojis or authored SVG icons belong.
