# Changelog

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
