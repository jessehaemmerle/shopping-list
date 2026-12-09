import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import HTTPTypes
import OpenAPIRuntime
import OpenAPIURLSession

/// Supplies the bearer token; `unauthorized()` runs on every 401 outside /v1/auth.
public protocol TokenProvider: Sendable {
    func token() async -> String?
    func unauthorized() async
}

/// Adds `Authorization: Bearer …` and a User-Agent to every request.
public struct AuthMiddleware: ClientMiddleware {
    let tokens: any TokenProvider
    let userAgent: String

    public init(tokens: any TokenProvider, userAgent: String) {
        self.tokens = tokens
        self.userAgent = userAgent
    }

    public func intercept(
        _ request: HTTPRequest,
        body: HTTPBody?,
        baseURL: URL,
        operationID: String,
        next: @Sendable (HTTPRequest, HTTPBody?, URL) async throws -> (HTTPResponse, HTTPBody?)
    ) async throws -> (HTTPResponse, HTTPBody?) {
        var request = request
        request.headerFields[.userAgent] = userAgent
        if let token = await tokens.token() {
            request.headerFields[.authorization] = "Bearer \(token)"
        }
        let (response, responseBody) = try await next(request, body, baseURL)
        if response.status.code == 401, !(request.path ?? "").hasPrefix("/v1/auth/") {
            await tokens.unauthorized()
        }
        return (response, responseBody)
    }
}

public enum APIFactory {
    /// The backend sends timestamps with milliseconds (`2026-12-08T10:00:00.000Z`).
    public static let configuration = Configuration(dateTranscoder: .iso8601WithFractionalSeconds)

    public static func makeClient(
        baseURL: URL,
        tokens: any TokenProvider,
        userAgent: String,
        transport: (any ClientTransport)? = nil,
        idleTimeout: TimeInterval = 20
    ) -> Client {
        let session = URLSessionConfiguration.default
        // For the SSE client this must exceed the 20 s ping interval.
        session.timeoutIntervalForRequest = idleTimeout
        #if !canImport(FoundationNetworking)
        // Fail fast offline (the offline queue retries); read-only in swift-corelibs-foundation.
        session.waitsForConnectivity = false
        #endif
        return Client(
            serverURL: baseURL,
            configuration: configuration,
            transport: transport ?? URLSessionTransport(configuration: .init(session: URLSession(configuration: session))),
            // Order: auth sees the raw 401 first, then errors become APIError.
            middlewares: [ErrorMiddleware(), AuthMiddleware(tokens: tokens, userAgent: userAgent)]
        )
    }
}
