# IC0000000192 Challenge Coverage Table

Status legend: **Implemented** (working code in repo) | **Tested (Automated)** (unit/interop/component test) | **Simulated / Scaffolded** (script ready, requires Docker/live run) | **Requires Partner / Field Trial** (physical material or railway-scale evidence needed).

| IC0000000192 Requirement | Prototype Implementation | Evidence Status | Still Required Outside This Repo |
| --- | --- | --- | --- |
| Difficult to alter or duplicate | ES256 compact JWS, controlled counter stock serials (single-use lifecycle), copy-sensitive patch zone hook | **Implemented & Tested (crypto)** | Real destructive adhesive, controlled stock paper, CDP calibration with held-out printers/devices |
| Visible evidence of alteration or reuse | Side-by-side verified field comparison, continuous route-line motif, visual ref, **Print mismatch** & **Cannot read** paths, per-leg punch/stamp cells | **Implemented** | Physical print/wear/moisture/crease trial using `docs/PHYSICAL_TEST_PLAN.md` |
| Unique digital authentication | Server-only ES256 signing, persisted key + rotation (`VERIFY_ONLY` overlap), shared Java + Browser WebCrypto interop fixture, stable `entitlement_id` across reissues | **Implemented & Tested (Java + Browser)** | Managed HSM/KMS integration & formal external security audit |
| Fast online & offline checks | Mobile PWA, Service Worker, versioned verification bundle, IndexedDB queue isolated per staff+device, `ASSIGNED_MODE` vs `UNRESTRICTED_BASELINE`, atomic `uq_boarding_accepted_entitlement_leg`, idempotent batch sync | **Implemented & Tested (verifier unit tests)** | Two-phone real LAN HTTPS disconnected field test & camera-to-result timing |
| Scanner, app & API interoperability | Rear camera (`getUserMedia` + torch), QR image import (`jsQR`), USB/BT handheld keyboard wedge input, mock booking adapter with `X-Adapter-Key` + `Idempotency-Key` + contract test | **Implemented; contract test ready** | Real hardware USB/BT scanner matrix & official railway booking protocol |
| Scale, cost & durability | Transactional outbox PDF worker, PostgreSQL partial unique indexes, 1- and 2-replica Docker Compose profiles, 7 parameterized k6 open-arrival-rate profiles, cost worksheet | **Implemented; load scripts ready (unrun)** | Actual k6 benchmark run on isolated hardware + 10×/100× cloud sizing validation |
