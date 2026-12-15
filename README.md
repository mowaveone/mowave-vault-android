# MoWave Vault for Android

Android SDK for MoWave Vault (`com.mowaveone:vault-android`, package `com.mowave.vault`). It encrypts the card on the device with the vault format, gives you the storage notice and the end user consent, and signs purchase approvals with a device key kept in the Android Keystore.

It never talks to the MoWave API and never needs your API key. Everything it produces goes to your server, which calls the API with the server SDK (`@mowave/sdk` or `mowave`).

Requires Android 8.0 (API 26) or newer.

## Install

The SDK is on Maven Central. Add it to your app module:

```kotlin
dependencies {
    implementation("com.mowaveone:vault-android:0.2.0")
}
```

To build it from source:

```sh
./gradlew assembleRelease        # build/outputs/aar/vault-android-release.aar
./gradlew publishToMavenLocal    # com.mowaveone:vault-android:0.2.0 in mavenLocal()
```

You can also include the folder as a Gradle module of your app. The only runtime dependency is `org.bouncycastle:bcprov-jdk18on:1.87`.

## Save a card

Your server reads the organization key once with `GET /v1/vault/encryption-key` and hands the JSON to the app. The key is public.

```kotlin
val encryptionKey = EncryptionKey.fromJson(jsonFromYourServer)
val form = CardFormState(business = "Your Company", locale = "pt-BR")

// Bind your fields to the state. Each call applies the mask and returns what the field shows.
numberField.text = form.onNumberChange(typed)     // groups of 4, 4-6-5 on Amex
expiryField.text = form.onExpiryChange(typed)     // MM/YY
nameField.text = form.onNameChange(typed)
form.onConsentChange(checkbox.isChecked)           // starts unchecked

try {
    val enrollment = form.submit(encryptionKey, endUser = "veu_...", device = device)  // device: this end user's KeystoreDeviceKey
    yourApi.post("/cards", enrollment.toJson())    // body for POST /v1/vault/cards
} catch (e: VaultError) {
    // form.errors has the translated text for each field (NUMBER, EXPIRY, NAME, CONSENT)
}
```

`CardFormState` gives you every label and text (`title`, `notice`, `consentText`, `numberLabel` and so on). Show the notice and the consent next to the card field, unchanged and with your business name (Terms of Service 14.3). Nothing is encrypted until the end user ticks the consent, and the fields are cleared right after encryption. The enrollment carries the envelope, the consent version and time, and no card data in the clear.

The SDK ships no UI widgets. It has no Jetpack Compose dependency so the AAR stays small and builds anywhere; build your screen with Views or Compose on top of `CardFormState`, `ApprovalFormState` and `VaultStrings`. With your own logic, `Vault.encryptCard` does the same with the same consent rule:

```kotlin
val enrollment = Vault.encryptCard(encryptionKey, endUser, CardInput(number, expMonth, expYear, name), consentAccepted = true, device = device)
```

The card is encrypted as envelope version 2. The encrypted content lists the device keys allowed to approve purchases with this card, so the MoWave executor pays only when the key that approved the purchase (or signed the end user's limits) is in that list, and nobody can change the list without encrypting the card again. By default the list holds the key of this device, the one that approves purchases, so create it first (see Register the device). `otherDeviceKeys` takes the public keys (`public_key` of each registration, SPKI in base64url) of the same end user's other devices, up to 5 keys in all with repeats removed. More than 5 throws `too_many_device_keys` and a key that is not a P-256 SPKI throws `invalid_device_key`, and nothing is encrypted. A new or replaced device is not in the list, so ask the end user to save the card again on it. Cards saved in version 1 keep working until the cutoff MoWave announces and then ask for a new save.

`Vault.encryptContact` does the same for the delivery contact (`POST /v1/vault/contacts`).

## Register the device

```kotlin
// your server: POST /v1/vault/end-users/{id}/devices/attestation-challenge, forward id and nonce to the app
val challenge = AttestationChallenge.fromJson(challengeJson)
val device = KeystoreDeviceKey.getOrCreate(context, endUser, attestationChallenge = challenge)  // P-256 in the Android Keystore
val registration = device.registration(endUser, name = "Pixel 8")  // carries attestation_proof with the Keystore chain
// your server: POST /v1/vault/end-users/{id}/devices with registration.toJson(), keep the returned id (vdev_...)
```

Live checks the hardware attestation on the server. The key is created with the server nonce as its attestation challenge, and the registration sends the Keystore certificate chain (leaf first) in `attestation_proof`. The server verifies it up to Google's attestation root, checks the nonce, that the key lives in the TEE or StrongBox and that it is the key being registered, and the device then shows `attestation_verified: true`. The nonce works once and for 10 minutes. A key that already exists was attested (or not) when it was created, so `getOrCreate` with a challenge throws `device_key_exists`; delete the key first when the device has to be registered again. Without a challenge the registration carries no proof, which only Sandbox accepts.

The key is created for signing only and cannot be exported. It goes into StrongBox when the device has one and into the TEE otherwise. The SDK reads the key's `KeyInfo` and declares `android_key` only when the Keystore reports it inside the TEE or StrongBox; a key kept in software (emulator, a device without a hardware keystore) is declared `software`, which Live refuses. `device.hardwareBacked` tells which one you got. Pass `requireUserAuthentication = true` to require a fingerprint, face or screen lock before each signature. If a key for that end user already exists without that requirement, `getOrCreate` throws `device_key_mismatch` instead of handing back a key that signs without unlocking: delete it, create it again and register the device again. With `authValiditySeconds = 0` hand `device.initSignature()` to `BiometricPrompt.CryptoObject` and finish with `device.signWith(signature, data)`.

`SoftwareDeviceKey` keeps the key in memory with the attestation `software`. Only Sandbox accepts it.

## Approve a purchase

When your agent creates a purchase it comes back as `requires_approval` with `approval.challenge`. Forward the purchase JSON to the app:

```kotlin
val purchase = PurchaseForApproval.fromJson(json)
val sheet = ApprovalFormState(purchase, business = "Your Company", locale = "en")   // throws if the challenge does not match
// show sheet.store, sheet.total, sheet.itemLines and, when sheet.cvvRequired, a CVV field bound to sheet.onCvvChange
val approval = sheet.approve(device, deviceId, encryptionKey)               // only after the end user taps approve
yourApi.post("/purchases/${purchase.id}/approve", approval.toJson())
```

Everything on the screen comes from the challenge the device signs. A purchase whose id, attempt, end user, card, store, amount, currency or items differ from it is refused, and so is an expired one. When the store needs the security code it is encrypted for that purchase and attempt only and never kept; when the store does not ask for it, it never leaves the device. Headless use goes through `Vault.checkChallenge` and `Vault.approvePurchase`. If the store showed a higher price, the purchase comes back to `requires_approval` with the store price in the items, a new challenge and `price_changed` true; show `sheet.priceChangedNotice` above the total and sign that challenge as it came. When the installment interest goes above the approved total it comes back the same way with `approval.reason` `installment_interest` (`approvalReason`), the same installments and the new total, and `priceChangedNotice` says the interest went above what the end user approved. A purchase in any other status, `outcome_unknown` included, is never signed.

For a purchase paid in installments the challenge carries the number (the `installments` line, present only above 1) and the total is the most the end user pays including interest. Show `sheet.installmentsRow` (label and number, read from the signed challenge and never from the purchase JSON) and `sheet.installmentsNote` under the total; both are null when paid at once. While the purchase is `processing`, `stage` is `awaiting_bank` when the end user has to approve the payment in their bank app; show them `VaultStrings.text(locale, "awaiting_bank")`.

A gift card, mobile top up or game currency purchase carries a `category` line, and only the device approves it. Show `sheet.categoryRow` (label and the translated name). A subscription carries `recurring_amount`, `recurring_interval` and `recurring_interval_count`, the renewal the end user signs; show `sheet.renewalText` (for example "Renews every month at $9.99" or "Renews every 3 months at $9.99") and `sheet.recurringNote` under it. All three are null otherwise and come from the signed challenge. When the purchase JSON carries `recurring` or `restricted_category` they have to match the challenge, and JSON null means none (null when the field is missing, `Optional.empty()` when it is null); a difference throws `challenge_mismatch`.

## Limits signed on the device

The end user's limits (`PUT /v1/vault/end-users/{id}/mandate`) are signed by the device, so your server cannot raise them alone.

```kotlin
val mandate = Mandates.signMandate(
    device, deviceId, endUser,
    MandateLimits(currency = "BRL", maxPerPurchaseMinor = 50_000, maxPerMonthMinor = 300_000, maxPerDayMinor = 100_000),
    // optional: let your server approve purchases up to R$ 200 at stores that do not ask for the security code
    ServerApproval(serverKey = "vsk_...", keyHash = "...", maxMinor = 20_000),
)
yourApi.put("/end-users/$endUser/mandate", mandate.toJson())

val revocation = Mandates.signRevocation(device, deviceId, endUser, revoke = lostDeviceId)
yourApi.post("/devices/$lostDeviceId/revoke", revocation.toJson())
```

Live accepts only a signed mandate. Pausing needs no signature (`POST /v1/vault/end-users/{id}/mandate/pause` from your server); resuming needs a new signed mandate with `paused` false. Each signed mandate carries `issued_at`, which has to be newer than the last one, so an old signed mandate never comes back.

`ContactInput` also takes `documentType` (`cpf`, `passport` or `national_id`), `documentNumber`, `documentCountry`, `documentExpiry`, `birthDate` (dates as YYYY-MM-DD) and `gender` (`m` or `f`, as on the document) for flights and stores that ask. `Vault.encryptContact` checks the CPF check digits, the country code and the dates before encrypting.

## Profile and bookings

The end user's profile (contact, address, identity, traveler and loyalty items) is encrypted on the device like the card and opens only in the MoWave executor, at the moment of a purchase or booking the end user approved. Your server and your agent never see it.

```kotlin
val item = ProfileItemInput("identity", mapOf(
    "given_name" to "Ana", "family_name" to "Souza", "gender" to "f", "birth_date" to "1990-05-17",
    "nationality" to "BR", "passport_number" to "FZ123456", "passport_country" to "BR", "passport_expiry" to "2031-08-30",
))
Profiles.validate(item)?.let { problem -> showError(problem.field, VaultStrings.profileErrorText(locale, problem.code)) }
val enrollment = Vault.encryptProfileItem(encryptionKey, endUser, item, label = "Me")
yourApi.post("/profile-items", enrollment.toJson())   // carries enrollment.id, the vpi_ id made on the device
```

The SDK creates the item id (`vpi_` and a lowercase ULID, `ProfileFields.newItemId`) on the device and seals it into the envelope with the end user and the kind, so an item never opens as another kind, for another end user or in place of another item. Pass `id` to `encryptProfileItem` only when you need to choose it yourself.

Each kind takes only its own fields from `ProfileFields.ITEM_FIELDS`, in catalog order, and empty ones are left out. Before anything is encrypted the SDK checks the CPF check digits, that dates exist (birth from 1900 to today, passport expiry today or later), two capital letter country and nationality codes, gender `m` or `f`, a loyalty program of 2 to 8 capital letters or digits, and email and E.164 phone when present. An address needs `uses` (`shipping`, `billing` or both); a loyalty item also sends its program in the clear. Preferences are saved by your server and are never encrypted here.

Your server uses the saved profile in a purchase or in a flight or hotel booking, which is a purchase with a `travel` block. There is no separate permission step. The approval is the control: when a purchase uses the profile, its challenge carries a `profile` line with, for each role, the item and the field types that go to the store or travel partner (`contact=vpi_...:name+email+phone,passenger.1=vpi_...:name+birth_date+passport`). `ApprovalFormState` shows `sharesTitle`, one row per role in `sharesRows` (the role name such as "Passenger 1", the item id your app labels, and the names of the field types such as "Date of birth", never the values) and `sharesNote`. The executor sends only the fields of the signed types. When the purchase JSON carries `profile` its roles, items and types have to match the challenge, or the approval throws `challenge_mismatch`.

Cancelling or changing a booking moves money the purchase approval did not cover, so it is also signed on the device (`mowave-vault-booking/v1`):

```kotlin
val action = BookingActionRequest.fromJson(json, travelJson)   // the action from .../cancellation or /changes, and the purchase travel
val sheet = BookingActionFormState(action, locale = "en")
// show sheet.title, sheet.bookingText, sheet.leavingLegs and sheet.joiningLegs, sheet.newTotalRow,
// sheet.refundRow or sheet.noRefundText, sheet.confirmLabel and sheet.declineLabel
yourApi.post("/travel/actions/${action.id}/confirm", sheet.confirm(device, deviceId).toJson())
```

A change that costs more than the booking is never signed (`change_requires_payment`), nor an action already confirmed, failed or expired (`booking_action_closed`).

The signed text carries where the refund goes (`refund_to` as the API returns it, `none` when it is null), and a change also carries the SHA-256 of the legs that go away, the new legs with their dates, the new total and the fee, built from the same action JSON the sheet shows. What the end user sees is what gets signed, and the API refuses the confirmation if any of it changed. A refund as airline credit (`refundTo` `voucher`) shows as credit with the airline, not back to the card. `Bookings.bookingText(action, issuedAt)` gives the exact text for an action, and `Bookings.changeText` with `Bookings.changeDigest` the change line, if you build your own screen. A change whose new legs lack `departure_date` is refused with `invalid_booking_action`. A refund above zero whose `refund_to` is not `original_form_of_payment`, `card` or `voucher` (`Bookings.REFUND_DESTINATIONS`) is refused with `invalid_booking_action` before it is shown.

## Security notes

- Card number and CVV are encrypted before leaving the app and only the MoWave executor can open them. Your server, the MoWave API and your logs see the envelope only.
- The envelope is an AES-256-GCM content key wrapped by a key from HKDF-SHA256 over P-256 ECDH and ML-KEM-768 together, so breaking one of the two does not open it. P-256, AES-GCM, ECDSA and SHA-256 come from the platform (JCA).
- ML-KEM-768 and HKDF come from the BouncyCastle lightweight API (`bcprov-jdk18on` 1.87, the version the MoWave server uses). BouncyCastle is never registered as a security provider. Its ML-KEM has not been independently audited, and the classical half of the hybrid still protects the envelope on its own.
- Signatures go to the API as raw `r || s`; the Keystore DER output is converted on the device.
- The registration declares `android_key` or `software` from the key's `KeyInfo`, and with an attestation challenge it sends the Keystore chain, which the server checks. `toString` of `AttestationProof` never shows the certificates.
- Plaintext byte buffers are zeroed after use. Kotlin strings cannot be wiped, so keep card fields out of logs, crash reports, analytics and saved instance state. `toString` of the SDK types never shows card data, and error messages never include it.

## Interoperability

Every release is checked against the shared Vault vectors generated from the MoWave server implementation. Envelopes are rebuilt byte for byte, and the approval challenges, device signatures, card brands and currencies match the other Vault SDKs (web, Flutter, Android and iOS) and the server SDKs.

## License

MIT. See [LICENSE](LICENSE).
