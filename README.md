<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/banner-dark.svg">
  <img src=".github/assets/banner-light.svg" width="880" alt="pam-native-contacts: Paged device contacts, the system new-contact form and a prefilled SMS composer.">
</picture>

**Device contacts and the SMS composer for PAM Native apps.**<br>
The system contact picker, paged contact reads, the new-contact form and a prefilled SMS composer, from PHP.

[![Packagist](https://img.shields.io/packagist/v/pushinbr/pam-native-contacts?label=packagist&color=f53003)](https://packagist.org/packages/pushinbr/pam-native-contacts)
[![Latest release](https://img.shields.io/github/v/release/push-in/pam-native-contacts?label=release&color=e3a008)](https://github.com/push-in/pam-native-contacts/releases/latest)
![PHP 8.5](https://img.shields.io/badge/php-8.5-777bb4)
[![CI](https://img.shields.io/github/actions/workflow/status/push-in/pam-native-contacts/ci.yml?branch=main&label=ci)](https://github.com/push-in/pam-native-contacts/actions/workflows/ci.yml)
[![License](https://img.shields.io/github/license/push-in/pam-native-contacts?color=1f6feb)](LICENSE)

[Install](#install) · [Quick example](#quick-example) · [Platforms](#platform-support) · [Permissions](#requirements) · [Docs](#docs) · [Issues](https://github.com/push-in/pam-native-contacts/issues)

</div>

<a id="install"></a>
## <picture><img src=".github/assets/icons/terminal.svg" width="22" height="22" alt=""></picture> Install

Inside a PAM Native project, add only this capability:

```sh
pam composer require pushinbr/pam-native-contacts
pam doctor --fix
```

Requires `pushinbr/pam-native` 1.58 or newer (plugin options compiled into the Swift target). The plugin is discovered from Composer; no manual registration is needed. New to PAM? Create a project with `pam init my-app --template native` (see the [PAM Native overview](https://pamphp.com/native/overview/)).

<a id="quick-example"></a>
## <picture><img src=".github/assets/icons/code.svg" width="22" height="22" alt=""></picture> Quick example

```php
use Pam\Native\Contacts\Contact;
use Pam\Native\Contacts\ContactField;
use Pam\Native\Contacts\Contacts;
use Pam\Native\Contacts\Sms;

// No permission: the user chooses, the app gets only what it asked for.
Contacts::pick([ContactField::Name, ContactField::PhoneNumbers], static function (array $contacts): void {
    // list<Contact>; [] when the user cancels
});

Contacts::openNewContactForm(static function (bool $saved): void {
    // true when the user saved a contact
});

// Only with "plugins": {"contacts": {"sms": true}} in pam-native.json (see below).
Sms::compose(['+5511999999999'], 'Hi!', static function (): void {});
```

`Contacts::pick()` opens the system contact picker and returns only the requested fields of the contacts the user chose; the others stay empty. `multiple: true` lets the user choose several. It needs no permission on either platform, which covers most apps: inviting a friend, filling a phone number, sharing with someone.

`Contacts::all()` reads the whole address book in pages of 250 and calls back once with every `Contact` (`id`, `displayName`, `givenName`, `familyName`, `phoneNumbers`, `emailAddresses`). It needs the contacts permission, which on Android the app has to declare itself (see [Permissions](#requirements)).

### SMS composer (option)

`Sms::compose()` opens the platform composer with the recipients and text filled in; it never sends a message automatically. It is off unless the app turns it on in `pam-native.json`:

```json
{
    "plugins": {
        "contacts": {
            "sms": true
        }
    }
}
```

App Review rejects apps that ship messaging they do not offer (guideline 2.5.19, hidden features), even when nothing calls it. So an app without the option compiles no MessageUI code and does not link MessageUI on iOS, and its Android manifest gets neither the `SENDTO smsto:` query nor the option's `<meta-data>`. There `Sms::isAvailable()` answers `false` and `Sms::compose()` fails with a message that names the `pam-native.json` line. Turn the option on only if the app offers sending an SMS.

### Picker by platform

| | Android 17+ | Android 7 to 16 | iOS 15+ |
| --- | --- | --- | --- |
| Picker | system `ACTION_PICK_CONTACTS` | `ACTION_PICK` of the contacts app | `CNContactPickerViewController` |
| `multiple: true` | yes (up to 50) | one contact | yes |
| `Name` | display, given and family name | display name only | display, given and family name |
| `PhoneNumbers` + `EmailAddresses` together | yes | fails: request one of them | yes |
| Values per field | the values the picker returns for the chosen contacts | the one row the user tapped | every value of the contact |

The Android 17 system picker serves apps that target SDK 36, the PAM Native default, because the module sets `EXTRA_USE_SYSTEM_CONTACTS_PICKER`; an Android 17+ build without a system app for `ACTION_PICK_CONTACTS` gets the `ACTION_PICK` column. Only contacts with at least one requested field can be chosen (`Name` alone allows every contact). Failures (no activity or presenter, no picker app, a picker already open) go to the `$failure` closure; without it they throw.

<a id="platform-support"></a>
## <picture><img src=".github/assets/icons/grid.svg" width="22" height="22" alt=""></picture> Platform support

| Platform | Support | Notes |
| --- | --- | --- |
| Android | API 24+ | Modules `contacts` and `sms`; no extra dependencies; the system picker from Android 17 (API 37) |
| iOS | 15.0+ | Contacts, ContactsUI; MessageUI only with the `sms` option |
| PAM Native | 1.58.0 to < 2.0.0 | From `pam-native.plugin.json`; PHP 8.5+ |

<a id="requirements"></a>
## <picture><img src=".github/assets/icons/shield.svg" width="22" height="22" alt=""></picture> Permissions and requirements

| Platform | Declared by the plugin |
| --- | --- |
| Android | No permission; package visibility (`<queries>`) for `ACTION_PICK_CONTACTS`, and with the `sms` option for `SENDTO smsto:` |
| iOS | `NSContactsUsageDescription` ("Find people you know."), used only by `Contacts::all()` |

`Contacts::pick()` and the new-contact form need no contacts permission (Android `ACTION_PICK_CONTACTS`/`ACTION_PICK` and `ACTION_INSERT`; iOS `CNContactPickerViewController` and `CNContactViewController`).

**`Contacts::all()` on Android:** the app declares the permission in its `pam-native.json` and asks for it with `Permissions::requestKind(PermissionKind::Contacts, ...)`:

```json
{
    "android": {
        "permissions": ["android.permission.READ_CONTACTS"]
    }
}
```

Without the declaration, `Contacts::all()` fails with a message that names it. Google Play limits `READ_CONTACTS`: apps that target Android 17 (API 37) or later may request it only when the Android contact picker is not sufficient, and the Play Console already asks every app that requests it for a declaration. Keep to `Contacts::pick()` unless the app needs the whole address book (a contact manager, a backup or sync app).

The plugin makes the Android 17 system picker visible to `Contacts::pick()`, and with the `sms` option the SMS composer on Android 11+, so `Sms` works without the app declaring `smsto` in `android.queries` (PAM Native 1.54 removed it from the host manifest).

<a id="migrating"></a>
## <picture><img src=".github/assets/icons/layers.svg" width="22" height="22" alt=""></picture> Migrating from the core

Moved out of the PAM Native core in 1.46: the core keeps only the base every app needs, and this feature ships as a plugin. The native module name and its wire payloads did not change.

The 1.46 core keeps the old class names (`Pam\Native\System\...` and the top-level value types) as deprecated aliases of this plugin's classes; they are removed in 1.47. Replace the imports with the `Pam\Native\Contacts\...` names above.

<a id="tests"></a>
## <picture><img src=".github/assets/icons/flask.svg" width="22" height="22" alt=""></picture> Tests

```bash
php tests/run.php            # after composer install
PAM_NATIVE_SRC=../pam-native/packages/native/src php tests/run.php
```

The Android harness in `android/` compiles and lints the module and runs its JVM and instrumented tests against a PAM Native checkout (`-PpamNativeAndroid=<pam-native>/android`). `ContactPickerInstrumentedTest` opens the real system picker in an app without `READ_CONTACTS` and taps the contacts with UI Automator. On macOS, `tests/ios-picker` checks the iOS picker's request and answer shaping against the real Contacts framework:

```bash
swiftc ios/Sources/ContactPickRequest.swift tests/ios-picker/main.swift -o /tmp/ios-picker && /tmp/ios-picker
```

### Evaluated packages

- `androidx.test.uiautomator:uiautomator` 2.4.1 (Google, Apache-2.0, stable; test-only): drives the system contact picker, which runs in another app. Not shipped to applications.

<a id="docs"></a>
## <picture><img src=".github/assets/icons/book.svg" width="22" height="22" alt=""></picture> Docs

- [PAM Native overview](https://pamphp.com/native/overview/)
- [PAM introduction](https://pamphp.com/introduction/)
- [Changelog](CHANGELOG.md)
- [Report an issue](https://github.com/push-in/pam-native-contacts/issues)

<a id="pam-ecosystem"></a>
## <picture><img src=".github/assets/icons/plug.svg" width="22" height="22" alt=""></picture> Part of the PAM ecosystem

<p align="center"><picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/pam-wordmark-dark.svg">
  <img src=".github/assets/pam-wordmark-light.svg" height="56" alt="PAM">
</picture></p>

PAM runs PHP natively on servers, desktops and phones. This repository is one piece of it.

| [**PAM**](https://github.com/push-in/pam) | [**PAM Desktop**](https://github.com/push-in/pam-desktop) | [**PAM Native**](https://github.com/push-in/pam-native) | [**Ecosystem**](https://github.com/push-in/pam#ecosystem) |
| --- | --- | --- | --- |
| the runtime and CLI | native desktop apps in PHP | native Android and iOS apps in PHP | every official package and plugin |

<sub>Docs: [pamphp.com](https://pamphp.com/introduction/) · [Issues](https://github.com/push-in/pam-native-contacts/issues)</sub>

<p align="center"><sub><a href="LICENSE">Apache License 2.0</a> · Made in Brazil by Pushin</sub></p>
