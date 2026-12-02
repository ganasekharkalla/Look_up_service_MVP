package com.twilio.lookup.shared.provider;

/**
 * The provider reported rate limiting (HTTP 429, or the proxy's {@code RATE_LIMITED}). It is still a transient failure
 * and maps to HTTP 503, but retrying inside the same request would only hit the same limit, so
 * {@code ResilientCall} does not retry it.
 */
public class RateLimitedProviderException extends TransientProviderException {

	public RateLimitedProviderException(String message) {
		super(message);
	}

	public RateLimitedProviderException(String message, Throwable cause) {
		super(message, cause);
	}
}
