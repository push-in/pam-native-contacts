# Changelog

## 0.3.0 - Unreleased

### Changed

- The SMS composer is the `sms` option, off by default (push-in/pam-team#737). App Review rejected a PAM app under
  guideline 2.5.19 (hidden features: messaging) for code it did not offer, and this plugin compiled the MessageUI
  composer and linked MessageUI into every app that only used contacts. Without the option, iOS compiles no
  MessageUI code (`#if PAM_OPTION_SMS`) and links no MessageUI; Android merges neither the `SENDTO smsto:` query
  nor the option's `<meta-data>`. `Sms::isAvailable()` then answers `false` and `Sms::compose()` fails with a
  message naming the `pam-native.json` line.
- Requires PAM Native 1.58.0 or later, which compiles plugin options into the plugin's Swift target.

### Upgrading

An app that calls `Sms::compose()` adds the option to its `pam-native.json`:

```json
{
    "plugins": {
        "contacts": {
            "sms": true
        }
    }
}
```

Every other app needs no change and stops shipping the SMS composer.

## 0.2.0 - Unreleased

### Added

- `Contacts::pick(array $fields, Closure $done, bool $multiple = false, ?Closure $failure = null)` with the
  `ContactField` enum (`Name`, `PhoneNumbers`, `EmailAddresses`): the user chooses contacts in the system picker
  and the app gets only the requested fields of those contacts, without any contacts permission. Android 17+
  uses the system picker (`ACTION_PICK_CONTACTS`, one-time access), older Android the contacts app's
  `ACTION_PICK`, iOS `CNContactPickerViewController`. A cancelled picker answers `[]`. On Android the
  module reads the result only from the picker session or contacts provider, so another app that answers
  `ACTION_PICK` cannot point it at a provider of the app itself. The picker intent sets
  `EXTRA_USE_SYSTEM_CONTACTS_PICKER`: the Android 17 system picker serves apps that target SDK 36 (the PAM
  Native default) only with it, and otherwise opens an empty "No apps can perform this action" chooser. An
  Android 17+ build without a system app for `ACTION_PICK_CONTACTS` gets `ACTION_PICK`.

### Changed

- Android: the plugin no longer declares `READ_CONTACTS`. Google Play lets apps that target Android 17 or later
  request it only when the Android contact picker is not sufficient (from 2027-01-27), and the Play Console
  already asks every app that requests it for a declaration; the plugin declared it for every app that
  installed it.
- Android: `Contacts::all()` in an app that does not declare `READ_CONTACTS` fails with a message naming the
  `pam-native.json` line to add, instead of "Contacts permission is not granted".
- The Android harness runs JVM tests and a UI Automator test of the real picker; the Gradle harness and tests
  are no longer part of the Composer dist.

### Upgrading

1. The plugin no longer declares `READ_CONTACTS` on Android.
2. An app that reads the whole address book with `Contacts::all()` adds `android.permission.READ_CONTACTS` to
   `android.permissions` in its `pam-native.json`; on Google Play that needs the declaration.
3. Every other app can switch to `Contacts::pick()`, which needs no permission. iOS is unchanged.

## 0.1.2 - 2026-11-19

- Fixed: Android 11+: the plugin manifest declares the SENDTO smsto: query, so Sms::isAvailable()/compose() keep working with PAM Native 1.54 (the host manifest no longer queries smsto).

## 0.1.1 - 2026-11-17

- Android 7.0/7.1 support: the plugin declares minSdk 24 and every newer Android API it uses has a version check and fallback. Requires PAM Native 1.53.1 or later.

## 0.1.0 - 2026-10-28

- First release: moved out of the PAM Native core (1.46) with the same native module name and wire payloads. Kotlin/JVM and PHP contract tests come from the core.
