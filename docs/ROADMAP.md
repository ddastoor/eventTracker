# Event Tracker — Feature Roadmap

All 13 `v1.0.5` features are shipped. This roadmap tracks the **14 planned future features** for Event Tracker.

Every item below is designed around the same core principles:
- **Offline-first & local-speed**: instant writes queued locally and synced in the background.
- **Private by default**: all data stays on-device and in your own Google Drive / Google Sheets—**zero new OAuth scopes** (remains scoped strictly to `drive.file`) and **zero third-party servers**.
- **Backwards-compatible**: existing `EventTypes`, `Events`, and `Shards` tabs continue working cleanly with older app versions and manual spreadsheet edits.

---

## 1. Richer Tracking

- [ ] **On-Device Receipt OCR ("Fill Note from Photo/Scan")**
  - *UX*: After attaching or capturing a receipt/document photo, offer a one-tap **Scan text into note** action to extract merchant, date, totals, or serial numbers directly into the event note.
  - *Technical*: Uses on-device Google ML Kit Text Recognition (`com.google.mlkit:text-recognition`); runs entirely locally with no cloud calls or extra permissions.
- [ ] **Optional Cost / Metric Tracking & Spend Charts**
  - *UX*: Allow each event type to optionally define a numeric metric and unit (e.g., `$` for expenses, `km` for odometer, `min` for workouts, `kg` for weight), with a numeric input on log/edit and totals, averages, and spend/metric trend lines in Charts.
  - *Technical*: Backwards-compatible optional columns (`metricUnit` on `EventTypes`; `value` on `Events`) that stay blank for standard count-only events and render natively in Vico charts alongside frequency series.
- [ ] **Start / Stop Live Duration Timer**
  - *UX*: Start an ongoing timer for an event type (e.g., workout, repair, focus session) with an active notification showing elapsed time and quick **Stop & Log** / **Cancel** actions.
  - *Technical*: Foreground notification / persistent start timestamp in local state (survives process death without draining battery); writes elapsed duration into the event note or optional metric field upon completion.
- [ ] **Multiple Attachments per Event**
  - *UX*: Attach more than one file to a single event (e.g., purchase invoice + warranty PDF + product photo) with a swipeable strip or thumbnail selector in the `EventsScreen` viewer pane.
  - *Technical*: Uploads additional files into the existing Drive `Attachments/` folder and stores secondary attachment metadata in a backwards-compatible `Attachments` sheet tab or JSON column while preserving single-attachment columns (`fileLink`, `fileId`, `fileName`, `fileMimeType`) for the primary file.

---

## 2. Smarter Insights & Visualizations

- [ ] **GitHub-Style Yearly Activity Heatmap & Streaks**
  - *UX*: A 52-week contribution-style calendar grid per event type (or across all events) highlighting intensity, current & longest streaks, and day-of-week frequency patterns.
  - *Technical*: Computed entirely on-device from the local event cache; lightweight Compose `Canvas` grid with tap-to-inspect day summaries and year switcher.
- [ ] **One-Tap Filtered PDF / CSV Report Export**
  - *UX*: Export the currently filtered view in `EventsScreen` (by event type, search query, or date range) as a clean printable PDF timeline or raw CSV file via the Android Share Sheet.
  - *Technical*: Uses Android's built-in `android.graphics.pdf.PdfDocument` and UTF-8 CSV writer into app cache shared via `FileProvider`—no external export services or storage permissions required.
- [ ] **Monthly / Year-in-Review Digest Card**
  - *UX*: Periodic summary card in Charts / Insights showcasing top event types, total counts (and spend/metrics when configured), busiest month/day, and an *"On this day last year"* lookback.
  - *Technical*: Derived purely from local Room/cached history with optional opt-in monthly notification reminder and shareable summary snapshot.

---

## 3. Everyday Phone Convenience & Polish

- [ ] **"Log Again Today" (1-Tap Duplicate Event)**
  - *UX*: One-tap action on any event in `EventsScreen` to log a fresh occurrence stamped *now*, copying its event type and note (and optional metric) with an immediate Undo snackbar.
  - *Technical*: Reuses the existing quick-log repository path and sync queue; intentionally does not duplicate the old attachment unless requested, keeping Drive storage tidy.
- [ ] **One-Tap "Tag Current Location"**
  - *UX*: Opt-in button in the Add/Edit event dialog that drops a Google Maps pin link (and optional place/coordinates label) directly into the note field.
  - *Technical*: Requests coarse/fine location only on explicit user tap (never in the background); formats a standard `https://maps.google.com/?q=lat,lng` URL that is automatically rendered as a tappable link by `SmartNoteText`.
- [ ] **Biometric App Lock**
  - *UX*: Optional toggle in Settings to lock the app behind Fingerprint / Face Unlock / device PIN on launch or after returning from background, plus privacy screen masking in Recents.
  - *Technical*: Built on `androidx.biometric:biometric` (`BiometricPrompt`) with `BIOMETRIC_STRONG | DEVICE_CREDENTIAL` fallback and `FLAG_SECURE` when enabled; local-only preference.
- [ ] **Material You Dynamic Color + True-Black AMOLED Dark Theme**
  - *UX*: Theme selector in Settings supporting System / Light / Dark, Material You Dynamic Color toggle (Android 12+), and a True-Black (`#000000`) AMOLED dark surface option.
  - *Technical*: Extends the Compose Material 3 theme using `dynamicDarkColorScheme` / `dynamicLightColorScheme` with a pure-black surface override persisted in local DataStore/SharedPreferences.

---

## 4. Organization for Growing History

- [ ] **Custom Preset Ordering & Categories / Groups**
  - *UX*: Drag-to-reorder Quick Add preset tiles and optionally organize event types under collapsible group tags (e.g., *Home*, *Car*, *Health*, *Personal*) across Quick Add, filters, and Charts.
  - *Technical*: Backwards-compatible optional `sortOrder` and `group` columns on `EventTypes`; older rows gracefully default to ungrouped / existing order.
- [ ] **Archive Retired Event Types**
  - *UX*: Archive event types you no longer actively log (e.g., an old car or completed project) so they disappear from Quick Add and type pickers without deleting historical events, charts, or Drive attachments; unarchive anytime from Event Types settings.
  - *Technical*: Optional boolean `archived` column on `EventTypes` (defaults to `false`), filtering archived types out of active pickers while keeping full visibility in historical timelines and charts.
- [ ] **Interactive Note Checklists**
  - *UX*: Markdown-style checklist lines (`- [ ]` / `- [x]`) inside event notes render as tappable checkboxes directly inside `EventsScreen` (ideal for maintenance checklists, packing lists, or doctor visit questions).
  - *Technical*: Parsed cleanly alongside `SmartNoteText`; toggling a checkbox updates the underlying note text in-place and enqueues a standard offline-first event edit sync, staying human-readable inside Google Sheets.

---

## Suggested Priority — Top 4 Bundle

For the highest day-to-day impact with clean incremental delivery, this **Top 4** bundle is recommended first:

1. **Optional Cost / Metric Tracking & Spend Charts** — Unlocks expense, odometer, and quantity tracking across existing life events with high analytical payoff.
2. **On-Device Receipt OCR ("Fill Note from Photo/Scan")** — Supercharges the existing receipt/photo attachment flow with instant, private text extraction.
3. **GitHub-Style Yearly Activity Heatmap & Streaks** — Delivers immediate visual insight into habits and recurrence patterns using data already in the app.
4. **"Log Again Today" (1-Tap Duplicate Event)** — Fast, low-risk polish win that removes repetitive typing for recurring real-world events.
