# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Users

Friends, classmates, and personal circles chatting daily on Windows desktops who want a focused, private desktop messenger without living inside a browser tab.

## Product Purpose

Waylink enables real-time personal and group messaging, voice notes, media/file sharing, and contact management from a standalone Windows desktop application. Success means users can sign in securely, reach friends instantly with live presence and read receipts, and keep conversations private and clutter-free.

## Positioning

Privacy-first personal desktop chat combining 2-step email verification, private chat mode, and strict user blocking (blocked contacts are hidden from both Chats and Contacts and managed solely in Settings) inside a standalone JavaFX `.exe`.

## Operating Context

- **Runtime environment:** Standalone Windows desktop application packaged via `jpackage` (`dist/waylink/waylink.exe`, shareable as `dist/waylink.zip`) with bundled JDK/JavaFX runtime.
- **Backend & sync:** Cloud WebSocket server and PostgreSQL database hosted on Render (`server/`), plus HTTPS email webhook for 6-digit verification codes.
- **Navigation model:** 4-tab desktop shell (`Chat`, `Contacts`, `Settings`, `Profile`) preceded by an authentication flow (`Welcome` → `Login` / `Sign Up` → `Verify Email`).

## Capabilities and Constraints

- **Confirmed capabilities:** Real-time 1-to-1 and group chat, typing indicators, delivered/read receipts, private chat mode, message pinning/forwarding/copy-paste, shared media & links viewer, voice note recording (start/stop/delete/send), image/video/file attachments, live presence, 2-step email verification (6-box code entry), persistent login session, Settings search, user blocking/unblocking, 12/24-hour clock toggle (12-hour default), and dark/light theme switching (dark mode default).
- **Mandatory product constraints:**
  - Preserve full-color Noto Emoji support across the emoji picker, message input box, chat bubbles, and sidebar previews.
  - Preserve the 4-tab desktop navigation structure (`Chat`, `Contacts`, `Settings`, `Profile`).
  - Keep JavaFX `javac -Xlint:all` clean with zero compiler warnings.
  - Keep `credentials.txt`, `out/`, and `dist/` untracked in Git (`.gitignore`).

## Brand Commitments

- **Name & tagline:** `waylink` — `"Connect. Chat. Share"`.
- **Assets:** `chatapp/Waylink_Logo.svg`, `chatapp/Switch_On.svg`, `chatapp/Switch_Off.svg`, `chatapp/Password_Hidden_Dark_Mode.png`, `chatapp/Password_shown_Dark_Mode.png`, `chatapp/Password_Hidden_White_Mode.svg`, `chatapp/Password_shown_White_Mode.svg`, `chatapp/noto_emojis.zip`, and `chatapp/emojis.txt`.
- **Theme identity:** Dark mode as the default experience with full Light mode parity across all views and dialogs.

## Evidence on Hand

- Production JavaFX desktop source in `chatapp/` (`ChatApp.java`, `ChatView.java`, `ContactsView.java`, `SettingsView.java`, `ProfileView.java`, `WelcomeView.java`, `LoginView.java`, `SignUpView.java`, `VerifyEmailView.java`, `EmojiPicker.java`, `EmojiUtil.java`, `Icons.java`, `ToggleSwitch.java`, `styles.css`).
- Cloud backend in `server/` (`Dockerfile`, `render.yaml`).
- Codebase documentation in `DOCUMENTATION.txt`.
- No external testimonials, pricing plans, or marketing metrics exist; do not fabricate them.

## Product Principles

1. **Privacy by default:** 2-step email verification, private chat mode, and complete hiding of blocked users keep personal circles safe and distraction-free.
2. **Instant clarity in conversation:** Live presence, typing indicators, read receipts, and full-color Noto Emojis make everyday desktop messaging feel immediate and human.
3. **Zero-friction desktop utility:** Familiar 4-tab navigation, Settings search, and self-contained `.exe` packaging keep common actions one click away without browser overhead.
4. **Dark-first, dual-theme parity:** Every screen, dialog, input, and custom icon remains legible and consistent in both dark and light themes.

## Accessibility & Inclusion

- High-contrast text and interactive controls required in both dark mode and light mode (including verification boxes, password visibility toggles, dialogs, and dropdowns).
- Standard keyboard shortcuts and flows supported (Enter to submit/send, Backspace & paste across 6-box verification input, Ctrl+C / Cut / Copy / Paste in chat and composer).
