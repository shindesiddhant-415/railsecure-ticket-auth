# Incremental Cost Worksheet (Prototype & Pilot Estimates)

> Prices below are **illustrative planning placeholders** in INR (`₹`) — replace with vendor quotes from your actual region/printer supplier before quoting pilot budgets. Optional copy-sensitive security material is priced separately.

| Cost Category | Baseline QR-Only | RailSecure v2 (Standard Paper) | Optional Security Add-on | Notes |
| --- | :---: | :---: | :---: | --- |
| Standard 80 mm thermal paper / ticket | *(quote)* | Same as baseline | — | No extra consumable for digital + leg-cell layout |
| A4 home PDF printing (passenger borne) | ₹0 (operator) | ₹0 (operator) | — | Re-downloads reproduce same credential |
| Controlled tamper-evident serial stock + destructive adhesive | — | — | *(vendor quote per 1,000 sheets)* | Optional for counter channel only |
| Experimental copy-sensitive patch ink/screening | — | — | *(vendor quote)* | Priced separately; uncalibrated in v2 |
| Manual leg punch / indelible stamp kit (per checker) | — | *(one-time tool cost)* | — | Amortized over thousands of journeys |
| Added checker seconds per boarding check | Baseline | *(measure in physical trial)* | *(measure)* | Stop/redesign if queue impact excessive |
| Reprint / jammed sheet overhead | *(measure)* | Tracked via `counter_stock.status = DAMAGED/VOIDED` | — | Accountable lifecycle |
| Standard smartphone PWA device | Reused existing staff phone | Reused existing staff phone | — | No proprietary scanner required |
| Hosting (low-cost single-origin VPS + managed PG) | *(small VPS quote)* | Same + Cloudflare free/low-tier edge | AWS Multi-AZ for scale path | See `docs/RUNBOOK.md` |

## Formula for Incremental Cost per Ticket

$$\Delta C_{\text{ticket}} = C_{\text{consumable}} + \frac{C_{\text{checker/sec}} \times \Delta t_{\text{sec}}}{1} + C_{\text{reprint}} + \frac{C_{\text{hardware}} + C_{\text{support}}}{N_{\text{tickets}}}$$

Leave unmeasured trial terms blank until collected in `docs/PHYSICAL_TEST_RESULTS_TEMPLATE.csv`.
