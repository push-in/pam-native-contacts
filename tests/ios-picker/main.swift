import Contacts
import Foundation

// Contacts::pick() request and answer shaping, compiled with
// ios/Sources/ContactPickRequest.swift (no UIKit or PamNative): macOS in CI,
// where Contacts is the real framework.

final class Tally: @unchecked Sendable {
    var failures = 0
    var passed = 0
}

let tally = Tally()

func expect(_ condition: Bool, _ what: String) {
    if condition {
        tally.passed += 1
    } else {
        tally.failures += 1
        print("FAIL \(what)")
    }
}

func rejects(_ fields: String, _ message: String) {
    do {
        _ = try PamPickRequest(fields: fields, multiple: false)
        expect(false, "\(fields.isEmpty ? "no fields" : fields) must be rejected")
    } catch {
        expect(error.localizedDescription == message, "\(fields): \(error.localizedDescription)")
    }
}

func ada() -> CNContact {
    let contact = CNMutableContact()
    contact.givenName = "Ada"
    contact.familyName = "Lovelace"
    contact.phoneNumbers = [
        CNLabeledValue(label: CNLabelPhoneNumberMobile, value: CNPhoneNumber(stringValue: "+44 20 7946 0000")),
        CNLabeledValue(label: CNLabelHome, value: CNPhoneNumber(stringValue: "+44 20 7946 0000")),
        CNLabeledValue(label: CNLabelWork, value: CNPhoneNumber(stringValue: " ")),
    ]
    contact.emailAddresses = [CNLabeledValue(label: CNLabelHome, value: "ada@example.test" as NSString)]
    return contact.copy() as! CNContact
}

rejects("", "The contact picker needs at least one field")
rejects("name,photo", "Unknown contact field photo")

let phones = try PamPickRequest(fields: "phoneNumbers,name", multiple: true)
expect(phones.name && phones.phoneNumbers && !phones.emailAddresses && phones.multiple, "fields and multiple are parsed")
expect(phones.enablingPredicateFormat == nil, "with the name requested every contact can be chosen")
expect(phones.displayedKeys == [CNContactPhoneNumbersKey], "only phone numbers are displayed")

let item = phones.item(ada())
expect(item["displayName"] as? String == "Ada Lovelace", "display name: \(item["displayName"] ?? "")")
expect(item["givenName"] as? String == "Ada" && item["familyName"] as? String == "Lovelace", "given and family names")
expect(item["phoneNumbers"] as? [String] == ["+44 20 7946 0000"], "phone numbers are unique and non-blank: \(item["phoneNumbers"] ?? "")")
expect(item["emailAddresses"] as? [String] == [], "emails were not requested")
expect(JSONSerialization.isValidJSONObject([item]), "the item is JSON")

let emails = try PamPickRequest(fields: "emailAddresses", multiple: false)
expect(emails.enablingPredicateFormat == "emailAddresses.@count > 0", "only contacts with an email can be chosen: \(emails.enablingPredicateFormat ?? "nil")")
let emailItem = emails.item(ada())
expect(emailItem["displayName"] as? String == "" && emailItem["givenName"] as? String == "", "the name was not requested")
expect(emailItem["phoneNumbers"] as? [String] == [], "phones were not requested")
expect(emailItem["emailAddresses"] as? [String] == ["ada@example.test"], "email addresses")

let both = try PamPickRequest(fields: "phoneNumbers,emailAddresses", multiple: false)
expect(
    both.enablingPredicateFormat == "phoneNumbers.@count > 0 OR emailAddresses.@count > 0",
    "a phone or an email enables a contact: \(both.enablingPredicateFormat ?? "nil")"
)

// A contact the picker returned without a key (never fetched) must not crash.
let partial = CNContact()
let partialItem = try PamPickRequest(fields: "name,phoneNumbers,emailAddresses", multiple: false).item(partial)
expect(partialItem["displayName"] as? String == "", "a contact without names has an empty display name")

if tally.failures > 0 {
    print("pam-native-contacts iOS picker: \(tally.failures) of \(tally.passed + tally.failures) checks failed")
    exit(1)
}
print("pam-native-contacts iOS picker: \(tally.passed) checks passed")
