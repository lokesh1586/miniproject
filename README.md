# CargoShare

College mini-project for sharing unused shipping-container capacity. The landing page uses illustrative routes and capacities.

## Frontend

Use Node.js 20.19+ on the 20.x line or Node.js 22.12+.

```sh
cd frontend
npm ci
npm run dev
npm test
npm run build
```

Vite prints the local development URL. Start the backend and sign in to open the dashboard for your account. Vite proxies API requests to port 8080.

## Backend

Use JDK 21, Maven 3.6.3 or newer, and MongoDB 6.0 or newer configured as a replica set. Transactions keep booking status and both capacity values in sync.

### Start MongoDB on Windows

#### Convert an existing local Windows service

Use these steps for an unauthenticated, loopback-only development service. They retain the existing MongoDB data directory. Plan for a brief outage and take a verified backup before changing the service configuration. See the [MongoDB standalone conversion guide](https://www.mongodb.com/docs/manual/tutorial/convert-standalone-to-replica-set/).

1. In an elevated PowerShell, run `sc.exe qc MongoDB` and find the file passed to `--config`. Check that the configuration binds to loopback and record its `storage.dbPath` and port. The commands below assume port 27017.
2. Run `Stop-Service MongoDB`, back up the configuration file and the stopped service's data directory, then add this top-level YAML setting to the existing configuration. Keep the same data path, bind address, port and service account.

   ```yaml
   replication:
     replSetName: rs0
   ```

3. Run `Start-Service MongoDB`. If this server has never been initialized as a replica set, run the following once using MongoDB Shell. Wait until `hello` reports both `setName: 'rs0'` and `isWritablePrimary: true`.

   ```powershell
   mongosh 'mongodb://127.0.0.1:27017/admin?directConnection=true' --eval "rs.initiate({_id:'rs0',members:[{_id:0,host:'localhost:27017'}]})"
   mongosh 'mongodb://127.0.0.1:27017/admin?directConnection=true' --eval 'db.hello()'
   ```

4. Start CargoShare using the replica-set connection configured for the application. Use the existing CargoShare database name in that URI if it differs from `cargoshare`. Verification decisions and booking updates require MongoDB transactions.

#### Start a separate local instance

These commands use port 27017. To run alongside an existing MongoDB service, choose a free port such as 27018 and use it in the server command, replica-set member address, and both application and test URIs.

1. Download and extract the [MongoDB Community Server Windows ZIP](https://www.mongodb.com/docs/v8.0/tutorial/install-mongodb-on-windows-zip/). Install [MongoDB Shell](https://www.mongodb.com/try/download/shell) separately and add it to PATH.
2. In PowerShell, set the path to your extracted server and start a local single-node replica set. Keep this terminal open.

```powershell
$mongod = 'C:\MongoDB\bin\mongod.exe'
$data = Join-Path $env:LOCALAPPDATA 'CargoShare\mongo'
New-Item -ItemType Directory -Force $data | Out-Null
& $mongod --dbpath $data --bind_ip localhost --port 27017 --replSet rs0
```

3. In another PowerShell terminal, initialize the replica set once. Wait until the second command reports `true`.

```powershell
mongosh 'mongodb://localhost:27017/?directConnection=true' --eval 'rs.initiate({_id:"rs0",members:[{_id:0,host:"localhost:27017"}]})'
mongosh 'mongodb://localhost:27017/?directConnection=true' --eval 'db.hello().isWritablePrimary'
```

### Run and test the backend

Set `SPRING_DATA_MONGODB_URI` to the application database on the replica set and `CARGOSHARE_TEST_MONGODB_URI` to the test replica set. Supply a Base64-encoded random key of at least 32 bytes through `CARGOSHARE_JWT_SECRET`.

```powershell
cd backend
mvn test
mvn spring-boot:run
```

Spring Boot listens on port 8080. Keep the same MongoDB data directory and URI across restarts. Backend tests create and drop randomly named test databases on the replica set specified by `CARGOSHARE_TEST_MONGODB_URI`.

### Authentication and provider approval

Supply a stable `CARGOSHARE_JWT_SECRET` from your deployment's secret store. Replacing the secret invalidates existing sessions. Use HTTPS outside local development. Sessions expire after 30 minutes, and sign-out revokes the current session on the server. The browser keeps the token in memory, so a page reload requires sign-in.

For one-time local admin setup, supply `CARGOSHARE_ADMIN_EMAIL` and `CARGOSHARE_ADMIN_PASSWORD` through your local secret store, then start the backend bound to loopback. Use an unused email and a password of at least 12 characters and at most 72 UTF-8 bytes. Remove both setup variables after provisioning.

Sign in with the new credentials to verify setup, then stop that backend and start it normally. The account stays in MongoDB. Setup preserves an existing administrator's password, refuses to promote existing users, and stops if a different administrator already exists.

### Provider and container verification

1. Register a provider. In **Admin → Provider approvals**, open the application checklist. Check company registration, the tax or business identifier, business email domain, identity call and starting limits against the provider's evidence. The starting-limits check records the Admin's attestation. All five checks are required before approval. Reopening a check suspends provider access and returns published containers to verification.
2. In **Provider → New listing**, enter the vessel, IMO, voyage, container ID, route, departure, remaining volume and weight, tariff, declaration and HS code. Upload the carrier booking or slot confirmation and the carrier’s authorization to share unused space.
3. In **Admin → Container verification**, review the provider account and the carrier evidence. Save all six checks before approving sharing. Use the restricted-cargo queue for flagged declarations. Rejection and correction return the listing to draft with a reason. Changes to the authorization, route, capacity or vessel details reopen verification.
4. Finder search uses the calendar date in Asia/Kolkata. Today and tomorrow are unavailable. The API checks the cutoff again at quotation, booking creation and final confirmation. Select a container, obtain an estimate and enter the cargo declaration, HS code and optional product code. Attach the invoice, packing list, photographs, MP4 video and any required shipment documents. Each upload has a 5 MiB limit. A Finder can also save a request with documentation pending.
5. In **Provider → Booking requests**, inspect the cargo evidence and complete nine checks. Record the physical inspection time, inspector, authorizing organization and clearance reference. Approve eligible cargo, request corrections with a reason, or reject it. A provider can flag a declaration for Admin review. Changing documents before confirmation reopens affected checks, compatibility and physical clearance. Previously flagged cargo returns to Admin review.
6. **Confirm booking** rechecks the approved listing, owner, departure, allocation and remaining CBM and kg in a MongoDB transaction. The “Other general cargo” category still requires final confirmation by an Admin after provider approval. Capacity is reserved at confirmation. Cancellation before loading releases it once.
7. Authorize loading against the recorded physical clearance. The first handover requires a seal and at least one loading photo and advances the booking to Loaded. Later handovers retain seal condition, evidence and server timestamps. A mismatch or break flags the booking. Loaded capacity remains allocated.

The Finder dashboard shows Documentation Pending, Under Provider Review, Correction Required, Cargo Approved, Booking Confirmed, Loading Authorized and Loaded as applicable. Rejected and cancelled requests retain their history. Cargo decisions, checklist changes and loading authorization are recorded in the existing audit log.

The verification rules accept comma-separated configuration through `CARGOSHARE_RESTRICTED_WORDS` and `CARGOSHARE_RESTRICTED_HS_PREFIXES`. Review the defaults in `backend/src/main/resources/application.properties` with the demo reviewer. Production connection and authentication use `SPRING_DATA_MONGODB_URI` and `CARGOSHARE_JWT_SECRET`. One-time Admin provisioning uses `CARGOSHARE_ADMIN_EMAIL` and `CARGOSHARE_ADMIN_PASSWORD`. File storage uses the configured MongoDB database.

### Existing listings and bookings

The upgrade adds fields to existing MongoDB documents without a bulk migration. Listings published before sharing checks were introduced need carrier authorization and Admin review before Finder search includes them again. Providers can edit the listing and submit it for verification under its existing ID. An older requested booking with a valid container assignment can receive documentation through booking history. Unassigned legacy requests require a fresh quote against an eligible container. Existing confirmed allocations retain their capacity and cancellation rules. Historical handovers remain available.

The backend suite uses generated database names on the selected test replica set. It exercises the Kolkata midnight boundary, checklist and physical-clearance gates, JWT file access, upload limits, document replacement, restricted goods, persistence and competing confirmations. Frontend tests cover the date calculation and request formats. For browser acceptance, check the native date picker, PDF preview, image orientation, MP4 playback and the full three-role workflow at phone and desktop widths. A reviewer must establish the authenticity of carrier authorization and physical clearance outside the application.

Real-time chat and live vessel tracking are not yet integrated.
