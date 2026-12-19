<?php

declare(strict_types=1);

namespace Pam\Native\Contacts;

/**
 * A kind of contact data that `Contacts::pick()` asks the system picker for.
 * Fields that are not requested come back empty.
 */
enum ContactField: string
{
    /** `displayName`, `givenName` and `familyName`. */
    case Name = 'name';

    /** `phoneNumbers`. */
    case PhoneNumbers = 'phoneNumbers';

    /** `emailAddresses`. */
    case EmailAddresses = 'emailAddresses';
}
