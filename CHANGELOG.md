# Changelog

## 0.1.1

- The approval challenge carries the restricted category (`gift_cards`, `mobile_top_up`, `game_currency`) and the renewal of a subscription. `PurchaseForApproval` reads `recurring` and `restricted_category`, and the approval is refused when they do not match the signed challenge.
- `ApprovalFormState` gives `categoryRow`, `renewalText` and `recurringNote` from the signed challenge, the last one saying the store can charge that amount on each renewal. `VaultStrings.categoryText` and `VaultStrings.renewalText` in English, Portuguese and Spanish.
- The README installs from Maven Central and uses "Your Company" as the business name in the examples.

## 0.1.0

First version on Maven Central: card and contact encryption in the Vault format (AES-256-GCM with the key wrapped by P-256 and ML-KEM-768 together), the storage notice and end user consent as form state, and purchase approvals signed with a device key in the Android Keystore or StrongBox.
