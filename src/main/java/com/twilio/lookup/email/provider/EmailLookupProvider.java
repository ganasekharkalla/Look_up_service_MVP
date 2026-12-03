package com.twilio.lookup.email.provider;

/** Source of email validation data. Services depend only on this interface. */
public interface EmailLookupProvider {

	/**
	 * @param normalizedEmail trimmed, lower-case address
	 * @return the provider's answer, including a verdict of {@code Invalid}
	 * @throws com.twilio.lookup.shared.provider.TransientProviderException for retryable failures
	 * @throws com.twilio.lookup.shared.provider.PermanentProviderException for failures that retrying cannot fix
	 */
	ProviderEmailResponse lookup(String normalizedEmail);

	/** Name of the data source, stored as {@code source} on each email record, for example {@code mock}. */
	String name();
}
