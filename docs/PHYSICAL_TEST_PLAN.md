# Physical Ticket Test Plan (Honest Evaluation Protocol)

> **Rule**: Never populate generated-image or on-screen results as physical print performance. Keep synthetic digital tests strictly separate from printed paper tests.

## 1. Specimen Matrix

Print using **Specimens & Tools** in the web app (`A4_HOME` at 300/600 DPI and `THERMAL_80` at 203 DPI):

| Specimen ID | Channel | Condition | Purpose |
| --- | --- | --- | --- |
| `S-CLEAN-CNT` | `COUNTER_PAPER` (80 mm) | Clean original | First-scan read rate & baseline time |
| `S-CLEAN-HOM` | `HOME_PDF` (A4) | Clean original | Baseline home PDF read rate |
| `S-REPRINT-HOM` | `HOME_PDF` (A4) | Clean second print of same PDF | Prove visual indistinguishability & digital/history detection |
| `S-COPY-CNT` | `COUNTER_PAPER` copy | Flatbed photocopy / scan-reprint | Measure missed copies without vs with physical marks |
| `S-EDIT-TEXT` | Either | Edited visible class/origin/date beside genuine QR | Test checker detection rate using **Print mismatch** |
| `S-FADE-THM` | `COUNTER_PAPER` | Heat-faded thermal sample | Measure degradation threshold & escalation path |
| `S-CREASE` | Either | Folded once across border (away from QR) & once near QR | Durability benchmark |
| `S-MOIST` | Either | Light moisture exposure | Contrast retention |
| `S-WEAR` | Either | Pocket handling wear (24–48 hrs) | False alarm rate on genuine worn prints |
| `S-MARKED` | Either | Legitimately punched/stamped Leg 1 cell | Repeat inspection must show expected mark with 0 false alarms |

## 2. Experimental Copy-Sensitive Patch Hold-Out Rule

If an experimental copy-detection patch is added later:
- Record image quality, score, and rescan reason.
- Hold out **entire tickets** and **at least one printer or phone camera** from calibration before evaluating.
- Until real calibration data exists, the app honestly returns **`PHYSICAL_CHECK_UNAVAILABLE`**.

## 3. Metrics to Record in `PHYSICAL_TEST_RESULTS_TEMPLATE.csv`

- Denominator (total scans attempted per group)
- First-scan read rate (within 3 s)
- Median and p95 decision time (camera-open → decision displayed)
- Incorrect suspicion (false positives) on genuine prints
- Missed photocopies / missed edited visible fields
- Incorrect boarding conflicts on repeat inspections / group siblings / reissues
- Inconclusive / manual escalation checks
- Compare **RailSecure v2** vs **QR-only baseline** on the exact same specimen set.

Leave any unmeasured cell blank with a note in `unmeasured_reason`.
