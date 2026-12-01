package br.com.wdc.framework.commons.http;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Generic HTTP transport abstraction.
 * <p>
 * Works with JSON as String and raw bytes,
 * compatible with the JVM (OkHttp) and TeaVM (XMLHttpRequest).
 */
public interface HttpTransport {

	/**
	 * Sets the access token supplier for authenticated requests.
	 * Implementations must include the token as the header "Authorization: Bearer {token}".
	 */
	default void setAccessTokenSupplier(Supplier<String> tokenSupplier) {
		// default no-op for transports that handle auth some other way
	}

	/**
	 * Sets the remote transaction id supplier. When it returns non-null, the implementation must include the header
	 * {@code X-Tx-Id: {txId}} in the requests, propagating the client-driven transaction to the server.
	 */
	default void setTransactionIdSupplier(Supplier<String> txIdSupplier) {
		// default no-op for transports that do not support remote transactions
	}

	/**
	 * Sets what renews the session when an authenticated call is refused with 401 — its access token expired. It
	 * returns {@code true} when the session was renewed: the transport then repeats the call once, with the access token
	 * the supplier gives now. {@code false}: the refusal rises.
	 */
	default void setSessionRenewer(BooleanSupplier renewer) {
		// default no-op for transports that handle an expired session some other way
	}

	/**
	 * POST JSON with authentication (if available).
	 *
	 * @param path relative path (e.g. "/api/products/fetch")
	 * @param body JSON request body (String)
	 * @return JSON response (String)
	 */
	String postJson(String path, String body);

	/**
	 * POST JSON with authentication, returning null for 404.
	 */
	String postJsonNullable(String path, String body);

	/**
	 * POST JSON without authentication (public endpoints).
	 */
	String postJsonPublic(String path, String body);

	/**
	 * POST JSON with an explicit authentication token.
	 */
	String postJsonWithAuth(String path, String body, String token);

	/**
	 * GET JSON without authentication.
	 */
	String getJson(String path);

	/**
	 * GET bytes with authentication. Returns null for 204 (nothing there); a 404 rises like the other errors.
	 */
	byte[] getBytes(String path);

	/**
	 * PUT bytes with authentication.
	 *
	 * @return true on success
	 */
	boolean putBytes(String path, byte[] data);

	/**
	 * A new random id (a UUID), unguessable and unique across clients: what a client names a call or a remote
	 * transaction by. A transport where {@link java.util.UUID#randomUUID()} is not what the platform offers gives its
	 * own.
	 */
	default String newId() {
		return java.util.UUID.randomUUID().toString();
	}

}
