# Family Plus Caregiver Seat & Entitlement Backend Specification

## 1. Overview & Scope
`MyAACApp` supports a **Family Plus** workflow where **one Google Play subscription covers up to two caregivers**:
1. **Subscription Owner (`OWNER`)** — the Google account that purchased or restored the Family Plus Google Play subscription.
2. **Invited Caregiver (`INVITED_CAREGIVER`)** — one additional caregiver account invited by the owner, granted Family Plus board-sharing permissions without purchasing a second subscription.

> **Important Separation of Concerns**
> - **App Entitlement & Seat Limit**: Verified and enforced by this backend service using Google Play Developer APIs + OIDC identity tokens.
> - **Shared Folder Storage ACLs**: Google Drive (or other SAF provider) folder permissions (`Editor` for caregivers, `Viewer` / read-only on child devices) are granted separately in Drive by the folder owner. The backend never accesses user board files, media, or Drive folders.

---

## 2. Client Build Configuration
The Android app (`app/build.gradle.kts`) reads two optional Gradle properties (defaulting to `""` when unconfigured):

| Gradle Property | `BuildConfig` Constant | Purpose |
|---|---|---|
| `myaac.familySeatBackendUrl` | `BuildConfig.FAMILY_SEAT_BACKEND_URL` | Base HTTPS URL of this backend (e.g., `https://api.example.com`) |
| `myaac.backendWebClientId` | `BuildConfig.BACKEND_WEB_CLIENT_ID` | Google Cloud OAuth 2.0 **Web Application** Client ID used as `requestIdToken(serverClientId)` audience |

When `FAMILY_SEAT_BACKEND_URL` is blank, `HttpFamilySeatBackendClient.isConfigured` is `false` and no mock or test entitlements exist in production (`src/main`) code.

---

## 3. Authentication
All endpoints require an HTTPS request carrying a Google-issued OIDC ID token:

```http
Authorization: Bearer <Google_OIDC_ID_Token>
Content-Type: application/json
Accept: application/json
```

### Server Token Verification Rules
1. Verify JWT signature against Google's JWKS (`https://www.googleapis.com/oauth2/v3/certs`).
2. Verify `iss` is `https://accounts.google.com` or `accounts.google.com`.
3. Verify `aud` matches `BACKEND_WEB_CLIENT_ID`.
4. Verify `exp` > current UTC time and `email_verified == true`.
5. Extract stable `sub` (`accountId`) and normalized lowercase `email`. Prefer `sub` once a seat is claimed; match pending invitations by normalized `email` on first claim and bind `sub` atomically.

---

## 4. Data Model & Seat Invariants

### Core Tables / Collections
1. **`subscription_entitlements`** (keyed by SHA-256 of `purchaseToken` or `linkedPurchaseToken` chain):
   - `subscriptionId` (UUID)
   - `packageName` (`com.kon.myaacapp`)
   - `productId` (`family_plus` / configured SKU)
   - `latestPurchaseToken` (encrypted at rest)
   - `orderId` (nullable string)
   - `ownerAccountId` (Google `sub`)
   - `ownerEmail` (lowercase string)
   - `status`: `ACTIVE | CANCELED_PENDING_EXPIRY | EXPIRED | REFUNDED | REVOKED`
   - `expiryTimeEpochMs` (int64)
   - `isAutoRenewing` (boolean)
   - `updatedAtEpochMs` (int64)
2. **`caregiver_seat_invites`** (at most 1 active/pending row per `subscriptionId`):
   - `subscriptionId` (FK)
   - `invitedEmail` (lowercase string)
   - `invitedAccountId` (nullable Google `sub`, bound upon `invite:claim`)
   - `status`: `PENDING | ACTIVE | REMOVED`
   - `invitedAtEpochMs` (int64)
   - `acceptedAtEpochMs` (nullable int64)

### Hard Invariants (Enforced Transactionally)
- **Maximum 2 Caregiver Seats (`MAX_CAREGIVER_SEATS = 2`)**:
  - Seat 1 is always `ownerAccountId`.
  - Seat 2 is at most **one** non-`REMOVED` (`PENDING` or `ACTIVE`) `caregiver_seat_invites` record.
  - `POST /v1/family-seats/invite` MUST fail with `409 Conflict` (`SEAT_LIMIT_REACHED`) if a `PENDING` or `ACTIVE` second seat already exists (unless the owner calls `PUT /v1/family-seats/invite` to atomically replace Seat 2).
- **Purchase Token Re-linking (`linkedPurchaseToken`)**:
  - When Google Play `purchases.subscriptionsv2.get` returns `linkedPurchaseToken`, supersede the previous token record so subscription renewals/upgrades preserve the existing owner and invited caregiver seat.
  - If a different `ownerAccountId` tries to link a `purchaseToken` already owned by another account, reject with `409 Conflict` (`PURCHASE_ALREADY_LINKED_TO_OTHER_OWNER`).
- **Immediate Revocation on Removal, Expiry, or Refund**:
  - `hasBoardSharingEntitlement` is `true` **iff**:
    - Subscription `status` is `ACTIVE`, OR `CANCELED_PENDING_EXPIRY` with `expiryTimeEpochMs > nowEpochMs`, **AND**
    - Caller is `ownerAccountId` (`OWNER`), OR caller matches Seat 2 (`status == ACTIVE` and `invitedAccountId == caller.sub`, or `status == PENDING` during claim) (`INVITED_CAREGIVER`).
  - When subscription status transitions to `EXPIRED`, `REFUNDED`, or `REVOKED`, `hasBoardSharingEntitlement` immediately evaluates to `false` for **both** owner and invited caregiver.
  - When owner removes or replaces Seat 2, the prior invited caregiver's `hasBoardSharingEntitlement` immediately evaluates to `false` and `role` becomes `NONE`.

---

## 5. REST API Contract

Implemented on the Android client in `com.kon.myaacapp.data.billing.HttpFamilySeatBackendClient`.

### Common Response Schema: `FamilySeatStatus` (`200 OK`)
```json
{
  "hasBoardSharingEntitlement": true,
  "role": "OWNER",
  "subscriptionStatus": "ACTIVE",
  "expiryTimeEpochMs": 1767225600000,
  "isAutoRenewing": true,
  "maxCaregiverSeats": 2,
  "usedCaregiverSeats": 2,
  "ownerEmail": "parent1@example.com",
  "invitedCaregiver": {
    "email": "parent2@example.com",
    "accountId": "109876543210",
    "status": "ACTIVE",
    "invitedAtEpochMs": 1735689600000,
    "acceptedAtEpochMs": 1735693200000
  }
}
```
- `role`: `"NONE" | "OWNER" | "INVITED_CAREGIVER"`
- `subscriptionStatus`: `"NONE" | "ACTIVE" | "CANCELED_PENDING_EXPIRY" | "EXPIRED" | "REFUNDED" | "REVOKED"`
- `usedCaregiverSeats`: `0` when inactive, `1` when only owner has a seat, `2` when Seat 2 is `PENDING` or `ACTIVE`.
- For `INVITED_CAREGIVER` callers, `invitedCaregiver` may omit internal identifiers if desired, while keeping `role = "INVITED_CAREGIVER"` and `hasBoardSharingEntitlement = true`.

### Common Error Schema (`4xx` / `5xx`)
```json
{
  "code": "SEAT_LIMIT_REACHED",
  "message": "Caregiver seat limit (2) reached. Remove or replace the second caregiver first."
}
```
Supported `code` values (`SeatBackendErrorCode`):
- `UNAUTHORIZED` (`401`)
- `NOT_SUBSCRIPTION_OWNER` (`403`)
- `INVITE_NOT_FOUND` (`404`)
- `SEAT_LIMIT_REACHED` (`409`)
- `PURCHASE_ALREADY_LINKED_TO_OTHER_OWNER` (`409`)
- `SUBSCRIPTION_INACTIVE` (`402` / `403`)
- `PURCHASE_INVALID` (`400`)
- `INVALID_EMAIL` (`400`)
- `SERVER_ERROR` (`500`)

---

### Endpoints

#### 5.1 `POST /v1/family-seats/play-purchase:link`
Called during **Restore & link purchase** (`restoreFamilyPurchase()`) and entitlement refresh when the device has a local Play purchase token.
- **Request Body** (`LinkPlayPurchaseRequest`):
  ```json
  {
    "packageName": "com.kon.myaacapp",
    "productId": "family_plus",
    "purchaseToken": "<google-play-purchase-token>",
    "orderId": "GPA.3312-4567-8901-23456"
  }
  ```
- **Server Behavior**:
  1. Call Google Play Developer API `purchases.subscriptionsv2.get(packageName, token = purchaseToken)`.
  2. Verify line item matches `productId`, check `subscriptionState`, `expiryTime`, and acknowledge purchase if unacknowledged.
  3. Bind `ownerAccountId = caller.sub` (or verify it matches existing owner) and upsert `subscription_entitlements`.
  4. Return `200 OK` with `FamilySeatStatus`.

#### 5.2 `GET /v1/family-seats/status`
Returns current server-verified entitlement and seat state for the authenticated caller (`OWNER`, `INVITED_CAREGIVER`, or `NONE`). If the caller's email matches a `PENDING` invite on an active subscription, the backend may either auto-bind `caller.sub` (`ACTIVE`) or return `INVITED_CAREGIVER` after `invite:claim`.

#### 5.3 `POST /v1/family-seats/invite:claim`
- **Request Body**: `{}`
- **Server Behavior**:
  1. Find a `PENDING` or `ACTIVE` invite matching `caller.sub` or normalized `caller.email` whose parent subscription is currently active.
  2. Bind `invitedAccountId = caller.sub`, `status = ACTIVE`, `acceptedAtEpochMs = now`.
  3. Return `FamilySeatStatus` (`role = "INVITED_CAREGIVER"`, `hasBoardSharingEntitlement = true`), or `404 INVITE_NOT_FOUND` / `403 SUBSCRIPTION_INACTIVE`.

#### 5.4 `POST /v1/family-seats/invite`
- **Request Body**: `{ "email": "parent2@example.com" }`
- **Server Behavior**:
  1. Require caller is `OWNER` of an active subscription (`403 NOT_SUBSCRIPTION_OWNER` / `SUBSCRIPTION_INACTIVE` otherwise).
  2. Reject self-invite (`INVALID_EMAIL`) and reject if Seat 2 is already `PENDING` or `ACTIVE` (`409 SEAT_LIMIT_REACHED`).
  3. Create `PENDING` invite for normalized `email` and return updated `FamilySeatStatus` (`usedCaregiverSeats = 2`).

#### 5.5 `PUT /v1/family-seats/invite`
- **Request Body**: `{ "email": "new-caregiver@example.com" }`
- **Server Behavior**:
  1. Require caller is `OWNER` of an active subscription.
  2. Atomically mark any existing Seat 2 invite `REMOVED` (revoking the previous caregiver immediately) and create a new `PENDING` invite for `email`.
  3. Return updated `FamilySeatStatus`.

#### 5.6 `DELETE /v1/family-seats/invite`
- **Server Behavior**:
  1. Require caller is `OWNER`.
  2. Mark Seat 2 `REMOVED` (`usedCaregiverSeats = 1`, `invitedCaregiver = null` or `status = REMOVED`).
  3. Return updated `FamilySeatStatus`.

---

## 6. Google Play Real-Time Developer Notifications (RTDN)
Configure a Cloud Pub/Sub push webhook in Google Play Console (**Monetization setup -> Real-time developer notifications**):
- On every `SubscriptionNotification` (`SUBSCRIPTION_EXPIRED`, `SUBSCRIPTION_REVOKED`, `SUBSCRIPTION_CANCELED`, `SUBSCRIPTION_ON_HOLD`, `SUBSCRIPTION_PAUSED`, `SUBSCRIPTION_RENEWED`, `SUBSCRIPTION_RECOVERED`) and `VoidedPurchaseNotification` (refunds/chargebacks):
  1. Re-query `purchases.subscriptionsv2.get` as the single source of truth.
  2. Update `subscription_entitlements.status` and `expiryTimeEpochMs`.
  3. On `VOIDED_PURCHASE` / `SUBSCRIPTION_REVOKED`, set `status = REFUNDED` / `REVOKED` immediately so subsequent client checks (`refreshEntitlements()` / `verifyEntitledForBoardSharing()`) revoke Family Plus access on both caregiver devices.

---

## 7. Decisions Needed Before Provisioning a Backend Service
1. **Hosting & Datastore Choice**:
   - e.g., **Firebase / Cloud Run + Cloud Firestore / Cloud SQL** vs. another managed backend. Given Google Play RTDN already uses **Google Cloud Pub/Sub** and Google OIDC auth, GCP (Cloud Run + Firestore/PostgreSQL) avoids cross-cloud IAM credentials.
2. **Caregiver Identity Provider Scope**:
   - The Android client currently uses **Google Sign-In OIDC (`GoogleSignInCaregiverIdentityProvider`)**, which aligns naturally with Android Play Store accounts and Google Drive folder sharing. Confirm whether non-Google email sign-in (e.g., Firebase Auth Email Link / Apple / Microsoft) is needed if a family uses OneDrive instead of Google Drive.
3. **Invitation Notification Mechanism**:
   - Decide whether `POST /v1/family-seats/invite` should send a transactional email to the second caregiver or rely on caregiver-to-caregiver messaging + tapping **“Restore & link purchase / Claim invite”** in the app (and sharing the Drive folder link).
4. **Seat Replacement Cooldown Policy**:
   - Decide whether to rate-limit how frequently an owner can `PUT /v1/family-seats/invite` (e.g., max 3 replacements per billing cycle) to prevent seat-rotation abuse.
5. **Play Console & GCP Credentials Provisioning**:
   - Create the OAuth 2.0 Web Client ID (`myaac.backendWebClientId`), link the Google Play Console project to a service account with `androidpublisher` read/acknowledge permissions, and configure the RTDN Pub/Sub topic.
