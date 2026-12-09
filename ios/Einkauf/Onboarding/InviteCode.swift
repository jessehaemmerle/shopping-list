import Foundation

enum InviteCode {
    /// Accepts the code itself or an invite link (`…/join/CODE`, `piepliste://join/CODE`).
    static func from(_ input: String) -> String? {
        let trimmed = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if let url = URL(string: trimmed), url.scheme != nil, case let .join(code)? = DeepLink.parse(url) {
            return clean(code)
        }
        return clean(trimmed)
    }

    private static func clean(_ raw: String) -> String? {
        let code = raw.uppercased().filter { !$0.isWhitespace && $0 != "-" }
        return code.count == 8 && code.allSatisfy { $0.isLetter || $0.isNumber } ? code : nil
    }
}
