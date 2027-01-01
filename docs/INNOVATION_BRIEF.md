# Innovation Brief — RailSecure v2

> **Disclaimer**: QR signing and copy-detection patterns (CDPs) already exist in industry and research. RailSecure v2 does **not** claim global novelty, patentability, perfect copy prevention, or verified nationwide throughput.

## 1. Design Hypothesis

Combining **four existing controls in one low-friction workflow** reduces disputed offline boardings and makes printed-ticket alteration easier to spot than a QR-only check:
1. **ES256 signed journey record** (verifiable offline in both Java and browser WebCrypto).
2. **Visible field comparison** (continuous route-line motif + short visual reference + dedicated *Print mismatch* path).
3. **Physical leg-marking cells** (punch/stamp only after confirmed boarding, never provisional offline claims).
4. **Coach-assigned offline primary mode** (one primary device per coach/segment during network loss, vs unrestricted baseline).

## 2. Existing Alternatives & QR-Only Baseline

| Approach | Strength | Weakness |
| --- | --- | --- |
| Paper-only visual inspection | Zero electronics needed | Easily altered/photocopied; no central reuse check |
| QR-only online check | Fast cryptographic check | Fails during tunnels/dead zones; misses edited visible text; blind to clean photocopies pre-scan |
| Proprietary hologram / smart paper | Strong physical barrier | High per-ticket consumable cost, specialized printer/reader lock-in |
| **RailSecure v2 hypothesis** | Works on standard phones + existing A4/thermal printers; adds optional controlled-stock serials separately | Requires staff workflow discipline; isolated offline partitions still need supervisor reconciliation |

## 3. Measurable Hypotheses & Stop/Redesign Criteria

- **H1 (Duplicate offline reduction)**: `ASSIGNED_MODE` produces fewer disputed duplicate boarding cases than `UNRESTRICTED_BASELINE` under simultaneous disconnected checking.
- **H2 (Acceptable referral overhead)**: Extra referral/queue time imposed on passengers when a non-primary checker scans does not exceed operational tolerance.
- **H3 (Tamper visibility)**: Checkers spot edited visible fields reliably using the side-by-side route motif & visual ref.

**Stop / Redesign Criterion**: If false alarms on genuine worn/faded tickets exceed **2%**, median check time rises above **5 seconds** over QR-only baseline, or staff referral workload outweighs prevented disputed boardings during controlled physical trials, simplify or drop the offending control rather than forcing friction onto staff and passengers.
