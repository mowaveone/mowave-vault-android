# Changelog

## 0.2.0

- End user profile. `Vault.encryptProfileItem` validates and encrypts contact, address, identity, traveler and loyalty items. The item id (`vpi_` and a lowercase ULID) is created on the device by `ProfileFields.newItemId` and sealed into the envelope with the end user and the kind, and the body carries it as `id`.
- The approval challenge may carry a `profile` line: for each role, the profile item and the field types that go to the store or travel partner. `ApprovalFormState.sharesRows` shows the role, the item and the field type names (`VaultStrings.fieldTypeText`), never the values. `PurchaseForApproval` reads `profile` with its `types`, and a mismatch with the challenge throws `challenge_mismatch`.
- `BookingActionFormState` and `Bookings.signBookingAction` sign the cancellation or change of a flight or hotel booking for `POST /v1/vault/travel/actions/{id}/confirm`.
- New end user texts from the shared strings, in English, Portuguese and Spanish.
- `BookingActionRequest.fromJson(json, travelJson)` reads the new total, the fee and the legs of a change, and the booking from the purchase `travel`. `BookingActionFormState` shows them in `bookingText`, `leavingLegs`, `joiningLegs`, `newTotalRow` and `penalty`. A booking action that is confirmed, failed or expired is refused with `booking_action_closed`, the API code, in `Bookings.signBookingAction` too.
- `VaultStrings.kindText` names a profile item kind, and `VaultStrings.textOrNull` reads a text that may be missing.
- The booking text (`mowave-vault-booking/v1`) carries `refund_to` as the API returns it (`none` when null) and, on a change, a `change` line with the SHA-256 of the legs that go away, the new legs with their `departure_date`, the new total and the fee, built from the same action JSON the sheet shows. `Bookings.bookingText` takes `refundTo` and `changeDigest`; new `Bookings.bookingText(action, issuedAt)`, `Bookings.changeText`, `Bookings.changeDigest` and `Bookings.NO_REFUND_TO`, and `BookingActionRequest.refundTo`. `ProfileRole.kind` keeps the item kind from the purchase JSON for `VaultStrings.kindText`, outside equality. A change whose new legs lack a date is refused with `invalid_booking_action`.
- A refund as airline credit (`refund_to` `voucher`) shows as "Goes back as credit with the airline" (`booking_refund_voucher`), and the new total of a change has its own label (`booking_new_total`), in English, Portuguese and Spanish.
- A booking action field present with the wrong type throws `invalid_booking_action` instead of being ignored, and a leg whose origin or destination is only spaces is not a leg.
- A refund above zero goes back to the card (`refund_to` `original_form_of_payment` or `card`) or as airline credit (`voucher`). Any other `refund_to`, null included, is `invalid_booking_action` before the sheet shows it or the device signs it. With nothing going back `refund_to` is null and signs `none`. New `Bookings.REFUND_DESTINATIONS`.

## 0.1.2

- Breaking change. `Vault.encryptCard` and `CardFormState.submit` now require `device`, the key of this device, which goes first in the list of devices allowed to approve purchases with the card. Create the device key before the card. `otherDeviceKeys` adds public keys (SPKI in base64url) of the same end user's other devices, up to 5 keys in all with repeats removed. More than 5 throw `too_many_device_keys` and a key that is not a P-256 SPKI throws `invalid_device_key`, before anything is encrypted.
- Cards are encrypted as envelope version 2. The encrypted card carries the hashes of those device keys, and the executor pays only when the approving key is in that list. This SDK no longer makes version 1 cards.
- A new or replaced device is not in the list, so the end user saves the card again on it. Cards already saved in version 1 keep working until the cutoff MoWave announces and then ask for a new save.
- `Envelopes.seal` and `Envelopes.aad` take the envelope version (version 2 only for cards). New `Envelopes.CARD_VERSION` and `DeviceKeys` with `MAX`, `hash` and `hashes` (`device_key_required` for an empty list).
- Contacts and CVVs stay on envelope version 1.
- `PurchaseForApproval.approvalReason` reads `approval.reason`; `priceChangedNotice` tells the end user when the installment interest went above the approved total, apart from a price rise.
- Source comments no longer point to internal code.

## 0.1.1

- The approval challenge carries the restricted category (`gift_cards`, `mobile_top_up`, `game_currency`) and the renewal of a subscription. `PurchaseForApproval` reads `recurring` and `restricted_category`, and the approval is refused when they do not match the signed challenge.
- `ApprovalFormState` gives `categoryRow`, `renewalText` and `recurringNote` from the signed challenge, the last one saying the store can charge that amount on each renewal. `VaultStrings.categoryText` and `VaultStrings.renewalText` in English, Portuguese and Spanish.
- The README installs from Maven Central and uses "Your Company" as the business name in the examples.

## 0.1.0

First version on Maven Central: card and contact encryption in the Vault format (AES-256-GCM with the key wrapped by P-256 and ML-KEM-768 together), the storage notice and end user consent as form state, and purchase approvals signed with a device key in the Android Keystore or StrongBox.
