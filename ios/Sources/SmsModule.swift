import Foundation
import PamNative
#if PAM_OPTION_SMS
import MessageUI
import UIKit
#endif

/// The SMS composer. Only apps with `"plugins": {"contacts": {"sms": true}}` in
/// pam-native.json compile it (`PAM_OPTION_SMS`, PAM Native 1.58.0 or later):
/// every other app ships no MessageUI code, which App Review reads as a hidden
/// messaging feature (guideline 2.5.19). Without the option the module answers
/// unavailable and refuses to compose, like the Android module.
public final class SmsModule: NSObject, NativeModule {
    static let optionOff = #"The SMS composer is off: add "plugins": {"contacts": {"sms": true}} to pam-native.json"#

    public override init() {
        super.init()
    }

    public func invoke(method: String, payload: Data, completion: @escaping ModuleCompletion) {
        switch method {
        case "isAvailable":
            do {
                completion(.success, try WireMap.encode([
                    "available": .flag(Self.canSendText()),
                ]))
            } catch {
                completion(.failure, Data(error.localizedDescription.utf8))
            }
        case "compose":
            compose(payload: payload, completion: completion)
        default:
            completion(.failure, Data("Unknown SMS method \(method)".utf8))
        }
    }

    #if PAM_OPTION_SMS
    private static func canSendText() -> Bool {
        MFMessageComposeViewController.canSendText()
    }

    private func compose(payload: Data, completion: @escaping ModuleCompletion) {
        do {
            let values = try WireMap.decode(payload)
            guard case let .text(rawRecipients)? = values["recipients"] else {
                throw SmsError.invalidRecipients
            }
            let recipients = rawRecipients
                .split(separator: "\n", omittingEmptySubsequences: true)
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            guard (1...50).contains(recipients.count),
                  recipients.allSatisfy({ $0.utf8.count <= 128 }) else {
                throw SmsError.invalidRecipients
            }
            let body: String
            if case let .text(value)? = values["body"] { body = value } else { body = "" }
            guard body.utf8.count <= 10_000 else { throw SmsError.bodyTooLong }
            guard MFMessageComposeViewController.canSendText() else {
                throw SmsError.unavailable
            }
            DispatchQueue.main.async { [weak self] in
                guard let self, let presenter = Self.presenter() else {
                    completion(.failure, Data(SmsError.noPresenter.localizedDescription.utf8))
                    return
                }
                let controller = MFMessageComposeViewController()
                controller.messageComposeDelegate = self
                controller.recipients = recipients
                controller.body = body
                presenter.present(controller, animated: true) {
                    completion(.success, Data())
                }
            }
        } catch {
            completion(.failure, Data(error.localizedDescription.utf8))
        }
    }

    private static func presenter() -> UIViewController? {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        var controller = scenes.flatMap(\.windows).first(where: \.isKeyWindow)?.rootViewController
            ?? scenes.flatMap(\.windows).first(where: { !$0.isHidden })?.rootViewController
        while let presented = controller?.presentedViewController { controller = presented }
        return controller
    }
    #else
    private static func canSendText() -> Bool {
        false
    }

    private func compose(payload: Data, completion: @escaping ModuleCompletion) {
        completion(.failure, Data(Self.optionOff.utf8))
    }
    #endif
}

#if PAM_OPTION_SMS
extension SmsModule: MFMessageComposeViewControllerDelegate {
    public func messageComposeViewController(
        _ controller: MFMessageComposeViewController,
        didFinishWith result: MessageComposeResult
    ) {
        controller.dismiss(animated: true)
    }
}

private enum SmsError: LocalizedError {
    case invalidRecipients
    case bodyTooLong
    case unavailable
    case noPresenter

    var errorDescription: String? {
        switch self {
        case .invalidRecipients: return "SMS requires between 1 and 50 valid recipients"
        case .bodyTooLong: return "SMS body exceeds 10000 bytes"
        case .unavailable: return "SMS is unavailable"
        case .noPresenter: return "No view controller is available for SMS"
        }
    }
}
#endif
