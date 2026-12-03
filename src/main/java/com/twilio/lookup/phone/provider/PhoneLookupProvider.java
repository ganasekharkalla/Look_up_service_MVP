package com.twilio.lookup.phone.provider;

import java.util.List;

/** Source of phone data. Services depend only on this interface. */
public interface PhoneLookupProvider {

	/**
	 * @param normalizedNumber E.164 number, already validated locally
	 * @param fields           snake_case names of the paid data packages to fetch ({@code line_type_intelligence},
	 *                         {@code sms_pumping_risk}); empty means a Basic lookup. Providers that cannot supply
	 *                         packages ignore this.
	 * @return the provider's answer, including a verdict of invalid
	 * @throws com.twilio.lookup.shared.provider.TransientProviderException for retryable failures
	 * @throws com.twilio.lookup.shared.provider.PermanentProviderException for failures that retrying cannot fix
	 */
	ProviderPhoneResponse lookup(String normalizedNumber, List<String> fields);

	/** Basic lookup, with no data packages. */
	default ProviderPhoneResponse lookup(String normalizedNumber) {
		return lookup(normalizedNumber, List.of());
	}

	/**
	 * Name of the data source, stored as {@code source} on each phone record: {@code twilio-proxy}, {@code veriphone}
	 * or {@code mock}.
	 */
	String name();
}
