# Role Permissions Matrix

All permissions are enforced **server-side** using Spring Security `@PreAuthorize` checks plus object-level checks (e.g. device ownership, channel restrictions). UI hiding is convenience only.

| Action / Endpoint | ISSUER | CHECKER | SUPERVISOR | ADMIN | Mock Adapter (`X-Adapter-Key`) |
| --- | :---: | :---: | :---: | :---: | :---: |
| Issue Counter / Home booking (`/api/v1/tickets/issue`) | Yes | No | No | Yes | Via `/api/v1/adapter/bookings` |
| Search & view tickets (`/api/v1/tickets/**`) | Yes | Yes | Yes | Yes | Own ref status lookup |
| Download Home PDF (`/api/v1/tickets/{id}/pdf`) | Yes | No | Yes | Yes | No |
| Download Counter Paper as PDF | **Denied (403)** | **Denied (403)** | **Denied (403)** | **Denied (403)** | **Denied** |
| Cancel / Reissue ticket | Yes | No | Yes | Yes | Via `/api/v1/adapter/tickets/**` |
| Manage Counter Stock (`/api/v1/stock`) | Yes | No | Read | Yes | No |
| Prepare offline bundle (`/api/v1/bundles/prepare`) | No | Yes | Yes | Yes | No |
| Verify online & Sync batch (`/api/v1/verify`, `/api/v1/sync/batch`) | No | Yes | Yes | Yes | No |
| View & filter review cases (`/api/v1/cases`) | No | Read | Yes | Yes | No |
| Assign, annotate, resolve, reopen case | No | No | Yes | Yes | No |
| Assign / hand over coach primary device | No | No | Yes | Yes | No |
| Enroll own device | No | Yes | Yes | Yes | No |
| Revoke device | No | No | No | Yes | No |
| Create/update staff accounts & roles | No | No | No | Yes | No |
| View signing key metadata (public only) | No | Yes | Yes | Yes | Public JWKS only |
| Rotate / revoke ES256 signing key | No | No | No | Yes | No |
| Read append-only audit log (`/api/v1/audit`) | No | No | Yes | Yes | No |
| Actuator Prometheus metrics | No | No | No | Yes | No |
