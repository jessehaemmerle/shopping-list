import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import HTTPTypes
import OpenAPIRuntime

/// HTTP error with the API's machine-readable code (`{"error":{"code":…}}`).
public struct APIError: Error, Sendable, Equatable {
    public let status: Int
    public let code: String?
    /// Raw body, e.g. the current item of a 409 version conflict.
    public let body: Data

    public init(status: Int, code: String?, body: Data = Data()) {
        self.status = status
        self.code = code
        self.body = body
    }

    /// Finds an APIError behind the runtime's ClientError wrapper.
    public static func from(_ error: any Error) -> APIError? {
        if let e = error as? APIError { return e }
        if let e = error as? ClientError { return from(e.underlyingError) }
        return nil
    }

    /// True for connection problems (offline, timeout, DNS…): retry later.
    public static func isNetwork(_ error: any Error) -> Bool {
        if error is URLError { return true }
        if let e = error as? ClientError { return isNetwork(e.underlyingError) }
        return false
    }
}

/// Turns every response ≥ 400 into an `APIError`, so call sites only handle success.
public struct ErrorMiddleware: ClientMiddleware {
    public init() {}

    public func intercept(
        _ request: HTTPRequest,
        body: HTTPBody?,
        baseURL: URL,
        operationID: String,
        next: @Sendable (HTTPRequest, HTTPBody?, URL) async throws -> (HTTPResponse, HTTPBody?)
    ) async throws -> (HTTPResponse, HTTPBody?) {
        let (response, responseBody) = try await next(request, body, baseURL)
        guard response.status.code >= 400 else { return (response, responseBody) }
        var data = Data()
        if let responseBody {
            data = try await Data(collecting: responseBody, upTo: 256 * 1024)
        }
        struct Envelope: Decodable {
            struct Body: Decodable { let code: String }
            let error: Body
        }
        let code = (try? JSONDecoder().decode(Envelope.self, from: data))?.error.code
        throw APIError(status: response.status.code, code: code, body: data)
    }
}

/// JSON decoder matching the API's date format, for bodies read outside the generated client.
public enum APIJSON {
    public static func decoder() -> JSONDecoder {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .custom { d in
            let raw = try d.singleValueContainer().decode(String.self)
            if let date = parseDate(raw) { return date }
            throw DecodingError.dataCorrupted(.init(codingPath: d.codingPath, debugDescription: "Invalid date \(raw)"))
        }
        return decoder
    }

    public static func parseDate(_ raw: String) -> Date? {
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return fractional.date(from: raw) ?? ISO8601DateFormatter().date(from: raw)
    }
}
