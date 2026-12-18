# UI conventions (v1.6.64)

One theme, in `app/src/main/java/ai/alal/app/ui/theme/`:

- `Color.kt`: full Material 3 light and dark schemes built on the brand violet (#5A4FCF),
  plus three extra roles: `colorScheme.warning`, `colorScheme.success`, `colorScheme.hairline`.
- `Type.kt`: typography (system font, semi-bold titles, 11sp minimum), shapes, and the
  `Space` steps (4, 8, 12, 16, 24, 32; 48 for touch targets).

Rules the screens follow:

- No literal colours in screens. Use roles: `primary` for the brand (it turns light violet
  in dark mode, where the raw brand colour is too dark to read), `onSurfaceVariant` for
  secondary text and icons, `outline`/`hairline` for borders, `error` for destructive and
  stop actions. The only literals left are the file-type badge colours.
- `background` is the page; `surface` is one step up (cards, composer). Depth is a tone
  change plus a 1dp hairline. No blur, no shadows, no gradients: they cost frames on
  low-end phones.
- Anything tappable is at least 40dp, 44 to 48dp for primary controls, with a content
  description that says what it does.
- Chat: the person's message is a `primaryContainer` bubble; the answer is plain text on the
  page at full width. Markdown is rendered block by block (see `MarkdownBlocks`).
- Empty, loading and error states say what is happening and what to do next.
