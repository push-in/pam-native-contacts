import Contacts
import Foundation

// Kept free of UIKit and PamNative so tests/ios-picker runs it on macOS with
// the real Contacts framework.

/// The fields `Contacts::pick()` asks for (the PHP `ContactField`).
struct PamPickRequest {
    let name: Bool
    let phoneNumbers: Bool
    let emailAddresses: Bool
    let multiple: Bool

    /// `fields` is the wire's comma-separated list; unknown or no fields fail.
    init(fields list: String, multiple: Bool) throws {
        let fields = list.split(separator: ",").map(String.init)
        if let unknown = fields.first(where: { !["name", "phoneNumbers", "emailAddresses"].contains($0) }) {
            throw PamPickRequestError(message: "Unknown contact field \(unknown)")
        }
        guard !fields.isEmpty else {
            throw PamPickRequestError(message: "The contact picker needs at least one field")
        }
        name = fields.contains("name")
        phoneNumbers = fields.contains("phoneNumbers")
        emailAddresses = fields.contains("emailAddresses")
        self.multiple = multiple
    }

    /// Contacts the user can choose: those with at least one requested value
    /// (a name alone enables every contact), as on Android.
    /// The format of `CNContactPickerViewController.predicateForEnablingContact`.
    var enablingPredicateFormat: String? {
        var clauses: [String] = []
        if phoneNumbers { clauses.append("phoneNumbers.@count > 0") }
        if emailAddresses { clauses.append("emailAddresses.@count > 0") }
        return name || clauses.isEmpty ? nil : clauses.joined(separator: " OR ")
    }

    var displayedKeys: [String] {
        (phoneNumbers ? [CNContactPhoneNumbersKey] : []) + (emailAddresses ? [CNContactEmailAddressesKey] : [])
    }

    /// The same item shape `list` returns, with fields that were not requested left empty.
    func item(_ contact: CNContact) -> [String: Any] {
        var displayName = ""
        var givenName = ""
        var familyName = ""
        if name {
            if contact.isKeyAvailable(CNContactGivenNameKey) { givenName = contact.givenName }
            if contact.isKeyAvailable(CNContactFamilyNameKey) { familyName = contact.familyName }
            if contact.areKeysAvailable([CNContactFormatter.descriptorForRequiredKeys(for: .fullName)]) {
                displayName = CNContactFormatter.string(from: contact, style: .fullName) ?? ""
            }
            if displayName.isEmpty {
                displayName = [givenName, familyName].filter { !$0.isEmpty }.joined(separator: " ")
            }
        }
        let phones = phoneNumbers && contact.isKeyAvailable(CNContactPhoneNumbersKey)
            ? contact.phoneNumbers.map(\.value.stringValue) : []
        let emails = emailAddresses && contact.isKeyAvailable(CNContactEmailAddressesKey)
            ? contact.emailAddresses.map { String($0.value) } : []
        return [
            "id": contact.identifier,
            "displayName": displayName,
            "givenName": givenName,
            "familyName": familyName,
            "phoneNumbers": Self.unique(phones),
            "emailAddresses": Self.unique(emails),
        ]
    }

    private static func unique(_ values: [String]) -> [String] {
        var seen = Set<String>()
        return values.filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty && seen.insert($0).inserted }
    }
}

struct PamPickRequestError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}
