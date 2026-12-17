<?php

declare(strict_types=1);

namespace Pam\Native\Contacts;

use Closure;
use InvalidArgumentException;
use JsonException;
use Pam\Native\Internal\Wire;
use Pam\Native\ModuleResultStatus;
use Pam\Native\Modules\NativeModules;
use RuntimeException;

use function count;
use function is_array;
use function is_string;

final class Contacts
{
    private const PAGE_SIZE = 250;

    private function __construct()
    {
    }

    /**
     * Reads the whole address book. Needs the contacts permission; on Android
     * the app declares `android.permission.READ_CONTACTS` in `android.permissions`
     * of its pam-native.json (the plugin does not). For contacts the user
     * chooses, `pick()` needs no permission.
     *
     * @param Closure(list<Contact>): void $callback
     */
    public static function all(Closure $callback): int
    {
        $contacts = [];
        $lastRequest = 0;
        $readPage = null;
        $readPage = static function (int $offset) use (&$readPage, &$contacts, &$lastRequest, $callback): void {
            $lastRequest = NativeModules::call(
                'contacts',
                'list',
                ['offset' => $offset, 'limit' => self::PAGE_SIZE],
                static function ($result) use (&$readPage, &$contacts, &$lastRequest, $offset, $callback): void {
                    if ($result->status === ModuleResultStatus::Failure) {
                        throw new RuntimeException($result->payload);
                    }

                    $values = Wire::decodeMap($result->payload);
                    $items = self::decodeItems((string) ($values['items'] ?? '[]'));
                    array_push($contacts, ...$items);
                    $hasMore = (bool) ($values['hasMore'] ?? false);
                    if ($hasMore) {
                        $next = $readPage;
                        if (!$next instanceof Closure) {
                            throw new RuntimeException('Contacts reader stopped unexpectedly.');
                        }
                        $next($offset + count($items));
                        return;
                    }
                    $readPage = null;
                    $callback($contacts);
                },
            );
        };
        $readPage(0);
        return $lastRequest;
    }

    /**
     * Opens the system "new contact" editor (Android ACTION_INSERT, iOS
     * CNContactViewController). No contacts permission is needed. `$done`
     * receives whether the user saved a contact. Failures (no activity or
     * presenter, no contacts app, form interrupted) go to `$failure`; without
     * it they throw.
     *
     * @param Closure(bool): void $done
     * @param null|Closure(string): void $failure
     */
    public static function openNewContactForm(Closure $done, ?Closure $failure = null): int
    {
        return NativeModules::call(
            'contacts',
            'openNewContactForm',
            [],
            static function ($result) use ($done, $failure): void {
                if ($result->status === ModuleResultStatus::Failure) {
                    if ($failure !== null) {
                        $failure($result->payload);

                        return;
                    }
                    throw new RuntimeException($result->payload);
                }
                $done((bool) (Wire::decodeMap($result->payload)['created'] ?? false));
            },
        );
    }

    /**
     * Lets the user choose contacts in the system contact picker and returns
     * only the requested fields of the chosen contacts. Needs no contacts
     * permission: Android 17+ `ACTION_PICK_CONTACTS` (one-time access to the
     * chosen data), `ACTION_PICK` on older Android, `CNContactPickerViewController`
     * on iOS.
     *
     * The picker shows only contacts that have at least one requested field.
     * `$done` receives the chosen contacts, or an empty list when the user
     * cancels. Below Android 17, and on an Android 17+ build without a system
     * app for `ACTION_PICK_CONTACTS`, the picker returns one contact and one
     * value: `$multiple` has no effect there, `Name` alone gives `displayName`,
     * and asking for both `PhoneNumbers` and `EmailAddresses` fails.
     * Failures (no activity or presenter, no picker, a picker already open)
     * go to `$failure`; without it they throw.
     *
     * @param list<ContactField> $fields
     * @param Closure(list<Contact>): void $done
     * @param null|Closure(string): void $failure
     */
    public static function pick(
        array $fields,
        Closure $done,
        bool $multiple = false,
        ?Closure $failure = null,
    ): int {
        $names = [];
        foreach ($fields as $field) {
            if (!$field instanceof ContactField) {
                throw new InvalidArgumentException('Contacts::pick() fields must be ContactField cases.');
            }
            $names[$field->value] = $field->value;
        }
        if ($names === []) {
            throw new InvalidArgumentException('Contacts::pick() needs at least one ContactField.');
        }

        return NativeModules::call(
            'contacts',
            'pick',
            ['fields' => implode(',', $names), 'multiple' => $multiple],
            static function ($result) use ($done, $failure): void {
                if ($result->status === ModuleResultStatus::Failure) {
                    if ($failure !== null) {
                        $failure($result->payload);

                        return;
                    }
                    throw new RuntimeException($result->payload);
                }
                $done(self::decodeItems((string) (Wire::decodeMap($result->payload)['items'] ?? '[]')));
            },
        );
    }

    /** @return list<Contact> */
    private static function decodeItems(string $payload): array
    {
        try {
            $items = json_decode($payload, true, flags: JSON_THROW_ON_ERROR);
        } catch (JsonException $error) {
            throw new RuntimeException('Native contacts payload is invalid.', previous: $error);
        }
        if (!is_array($items) || !array_is_list($items)) {
            throw new RuntimeException('Native contacts payload is invalid.');
        }

        return array_map(static function (mixed $item): Contact {
            if (!is_array($item)) {
                throw new RuntimeException('Native contact entry is invalid.');
            }
            return new Contact(
                id: (string) ($item['id'] ?? ''),
                displayName: (string) ($item['displayName'] ?? ''),
                givenName: (string) ($item['givenName'] ?? ''),
                familyName: (string) ($item['familyName'] ?? ''),
                phoneNumbers: self::stringList($item['phoneNumbers'] ?? []),
                emailAddresses: self::stringList($item['emailAddresses'] ?? []),
            );
        }, $items);
    }

    /** @return list<string> */
    private static function stringList(mixed $values): array
    {
        if (!is_array($values)) {
            return [];
        }
        return array_values(array_map('strval', array_filter(
            $values,
            static fn (mixed $value): bool => is_string($value) || is_numeric($value),
        )));
    }
}
