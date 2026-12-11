# Frontend integration requirements

The dashboards use the listing, search, quotation, booking and provider-approval APIs. Booking confirmation reserves capacity. Loading evidence is recorded separately on a handover.

## Messaging — not yet integrated

An authenticated integration must list conversations scoped to the current participant, open a conversation for an authorized listing or booking, fetch its messages, send a message and acknowledge read state. Each conversation needs an opaque ID, participant display names, a listing or booking reference and an unread count. Each message needs its ID, sender display name, server timestamp and body. The service must verify participation on each operation. No contact details are inferred from account records.

## Live vessel tracking — not yet integrated

Shipment progress requires an authorized booking-to-shipment association, verified event status and timestamp, and any linked vessel identifier and schedule. A vessel map additionally requires verified coordinates and observation time. Operational status writes require separately authorized transitions. Completed shipment history requires verified completion events.

## Finder dates and booking requests

The Finder and API use the countries, cargo categories, calendar timezone and lead time in `shared/finder-search.json`. Search, quote, booking creation and confirmation require departure on or after the Kolkata calendar date plus two days.

Use the existing quote endpoint, then `POST /api/provider/listings/{listingId}/bookings` with `quoteId` and `documents`. The quote supplies category, dimensions in cm, package quantity and total gross weight in kg. Omit documents to save a Documentation Pending request. With complete documents the status is `REQUESTED`, displayed as Under Provider Review. Fetch role-scoped bookings through `GET /api/provider/listings/bookings`.

The documents object contains `description`, `hsCode`, optional `stockCode`, `invoice`, `packingList`, `photos[]`, `video`, `additional[]` and `declared`. File values are UUIDs returned by the authenticated upload endpoint. A provider can require additional documents in a correction request.

## Evidence

Upload one multipart `file` and its `kind` to `POST /api/provider/listings/evidence`. The 5 MiB per-file limit also applies to video. PDF, JPEG, PNG and MP4 are identified by content signatures.

| Use | Kind | Accepted formats |
| --- | --- | --- |
| Carrier sharing authorization and booking or slot proof | PROOF | PDF, JPEG, PNG |
| Loading and handover photos | PHOTO | JPEG, PNG |
| Finder invoice, packing list, additional paperwork | INVOICE, PACKING_LIST, ADDITIONAL | PDF, JPEG, PNG |
| Cargo photographs | CARGO_PHOTO | JPEG, PNG |
| Cargo verification video | VIDEO | MP4 |

`GET /api/provider/listings/evidence/{id}` requires a bearer session. The uploader and Admin have access. An assigned provider can read Finder files referenced by their bookings. Booking participants can read attached handover photos. Downloads use a generated filename, detected media type and no-store caching. The client fetches preview blobs with the session and revokes temporary object URLs.

## Admin sharing review

Provider account approvals retain their existing checklist API. A listing uses `proofRef` for the carrier booking and `authorizationRef` for permission to share. The Admin queue displays the account from `GET /api/admin/listings/{id}/provider`. Save each check with `PUT /api/admin/listings/{id}/checklist/{item}` and a JSON body containing `version` and `complete`.

The six item keys are `IDENTITY`, `CARRIER_AUTHORIZATION`, `VESSEL`, `CONTAINER`, `SLOT` and `CAPACITY`. Send listing decisions to `POST /api/admin/listings/{id}/{verify|correct|reject|clear|deny}` with the displayed version. Correction, rejection, safety clearance and denial require a reason. Carrier evidence, all six checks, an approved provider and an eligible safety decision are required for publication.

## Cargo review and loading

All actions below use `POST /api/provider/listings/bookings/{id}/{action}`. Use the latest `cargoReview.revision` when indicated, starting at zero for a legacy booking. A stale review returns HTTP 409.

| Action | Caller and body | Result |
| --- | --- | --- |
| documents | Owning Finder, revision and documents | Submits or replaces documentation before allocation. Changed evidence reopens the corresponding checks and invalidates prior inspection clearance. |
| check | Assigned provider, revision, item and complete | Updates a checklist item on a request under review. |
| inspection | Assigned provider, revision, inspector, authority, clearanceReference and inspectedAt (ISO instant) | Records a completed authorized physical inspection and marks its check complete. |
| correct / reject | Assigned provider or Admin, revision and reason | Returns a correction request or rejects the cargo. A correction may include additionalRequired. |
| flag / clear / deny | Provider or Admin may flag. Only Admin may clear or deny. Supply revision and reason. | Routes a safety decision through Admin review. Denial rejects the booking. |
| approve | Assigned provider, revision | Requires complete documentation, all nine checks, inspection and an eligible safety decision. |
| confirm | Assigned provider or Admin, no body | Allocates volume and weight transactionally. Admin confirms the “Other general cargo” category. |
| authorize | Assigned provider or Admin, revision | Requires confirmed allocation, verified sharing permission and recorded physical clearance. |
| handovers | Assigned provider or Admin, sealNumber, status and photoRefs | Records loading or a later seal handover. Loading requires authorization and a photo. |
| cancel | Booking participant or Admin, no body | Releases confirmed or loading-authorized capacity once if loading has not occurred. |

Cargo check keys are `DESCRIPTION`, `HS_STOCK`, `INVOICE`, `PACKING_LIST`, `PHOTOS`, `VIDEO`, `DIMENSIONS`, `COMPATIBILITY` and `INSPECTION`. Restricted descriptions and HS prefixes use the existing backend configuration. Previously flagged cargo requires fresh Admin review after resubmission.

## MongoDB

Listings add `authorizationRef` and `sharingChecks`. Bookings embed `cargoReview` with document references, Finder contact, checks, safety decision, inspection details, reason and revision. The existing `verification_files` collection holds private bytes, uploader, kind, detected type, filename, byte count and timestamp. The existing `audit_events` collection records decisions in the same transaction as the reviewed record. The existing unique quote index, listing version and MongoDB replica-set transactions protect capacity and assignment. No data backfill is required to start the application.
