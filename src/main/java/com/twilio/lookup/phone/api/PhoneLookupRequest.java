package com.twilio.lookup.phone.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.Objects;

/**
 * @param phoneNumber national or international number
 * @param countryCode optional two-letter ISO region, used when {@code phoneNumber} has no leading +
 * @param fields      optional paid data packages to include. Null or empty means a Basic lookup. Only the packages the
 *                    lookup proxy allows are accepted; anything else gives a 400
 */
public record PhoneLookupRequest(
		@NotBlank String phoneNumber,
		@Pattern(regexp = "^[A-Za-z]{2}$", message = "must be a two-letter ISO country code") String countryCode,
		List<@Pattern(
				regexp = "^(line_type_intelligence|sms_pumping_risk)$",
				message = "allowed fields are line_type_intelligence, sms_pumping_risk") String> fields) {

	/** Basic lookup, with no data packages. */
	public PhoneLookupRequest(String phoneNumber, String countryCode) {
		this(phoneNumber, countryCode, null);
	}

	/** The requested packages without nulls or duplicates, sorted so that provider calls are deterministic. */
	public List<String> fieldsOrEmpty() {
		return fields == null ? List.of() : fields.stream().filter(Objects::nonNull).distinct().sorted().toList();
	}
}
