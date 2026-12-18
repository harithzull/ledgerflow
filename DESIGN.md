# LedgerFlow Visual Design Direction

## Design Read
Reading this as: Financial ledger and reconciliation operations console for accounting engineers and finance operations teams, in a Classic Double-Entry Paper Ledger and Clearinghouse style, dial ENERGY 1 / RHYTHM 2 / MOTION 1.

## Dial Settings
- **ENERGY 1 (Calm):** Financial tools require trust, legibility, and zero visual noise.
- **RHYTHM 2 (Balanced with deliberate breaks):** Asymmetric split between the Chart of Accounts register and the Transfer Entry Ticket, full-width structured journal table, and focused single-column operational forms.
- **MOTION 1 (Functional state transitions only):** Crisp focus rings, hover/active states, and zero decorative entrance animations. Respects `prefers-reduced-motion: reduce`.

## Color Palette (2 Core Colors + 1 Accent + Neutrals)
- **Canvas (Light Default):** `#F7F6F2` (warm archival ledger paper; distinguishes the console from generic cold-white or dark-tech templates)
- **Sheet Surface:** `#FFFFFF` separated by `1px solid #D8D4C9` rules (flat, print-inspired precision with zero floating drop shadows)
- **Primary Ink:** `#17191C` (>15:1 contrast) and **Secondary Ink:** `#525760` (>6.7:1 WCAG AA contrast)
- **Core Color 1 (Clearinghouse Forest Green):** `#134E3A` (primary actions, active navigation underline, verified trial-balance state)
- **Core Color 2 (Ledger Charcoal):** `#1F2937` (headings and structural double rules)
- **Single Accent (Bookkeeping Red Ink):** `#A62626` (discrepancies, reversals, overdraft blocks, dead-letter events)
- **Dark Mode (`data-theme="dark"`):** `#121417` canvas, `#191C21` surface, `#ECEAE4` primary ink, `#A7ADB7` secondary ink, `#4ADEA8` verified forest tint, `#F27A7A` error ink (all verified >= 4.5:1 WCAG AA).

## Typography
- **Display & Section Headings:** `Newsreader` (editorial serif that anchors the accounting journal identity and separates LedgerFlow from generic sans-serif dashboards).
- **Interface Copy & Controls:** `IBM Plex Sans` (high-legibility enterprise UI face).
- **Monetary Amounts & Codes:** `IBM Plex Mono` (`font-variant-numeric: tabular-nums`) restricted strictly to figures, account codes, and transaction references for vertical decimal alignment.

## Identity Motif
- **Double-Rule Accounting Underline (`border-bottom: 3px double`):** The universal visual signature of a reconciled double-entry balance sheet, repeated on the masthead, trial-balance proof strip, and table total rows.

## One-Line Decision Reasons (R-31)
- **Why warm archival light default + dark toggle:** Accounting operators spend hours reading figures; paper-tone contrast reduces eye strain while a full dark theme supports night/ops environments.
- **Why Newsreader + IBM Plex Sans + IBM Plex Mono:** Serif headings establish institutional authority, IBM Plex Sans keeps forms crisp, and tabular monospace aligns decimal places vertically.
- **Why zero Lucide icons and zero gradients:** Financial numbers and semantic status labels carry more information than decorative icons or neon gradients.
- **Why register tables instead of nested card grids:** Accounts and journal entries are relational records; tabular registers let engineers compare balances and debits/credits at a glance without nested-box clutter.
- **Why sharp 2px/4px corners instead of pill radii:** Architectural corners match ledger stationery and reserve shape variation for hierarchy (4px inputs/buttons, 2px inline status stamps).
