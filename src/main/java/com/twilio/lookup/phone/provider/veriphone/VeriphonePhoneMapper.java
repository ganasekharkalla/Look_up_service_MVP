package com.twilio.lookup.phone.provider.veriphone;

import com.twilio.lookup.phone.provider.ProviderPhoneResponse;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Maps a Veriphone {@code /v2/verify} payload to the provider-neutral {@link ProviderPhoneResponse}. Veriphone has no
 * line status, SIM swap, caller name or other data packages, so those stay null.
 */
@Component
public class VeriphonePhoneMapper {

	public ProviderPhoneResponse toProviderResponse(Map<String, Object> payload) {
		String e164 = text(payload.get("e164"));
		String phoneNumber = e164 != null ? e164 : text(payload.get("phone"));
		boolean valid = Boolean.parseBoolean(String.valueOf(payload.get("phone_valid")));
		return new ProviderPhoneResponse(
				text(payload.get("country_prefix")),
				text(payload.get("country_code")),
				phoneNumber,
				text(payload.get("local_number")),
				valid,
				List.of(),
				new ProviderPhoneResponse.LineTypeIntelligence(
						lineType(text(payload.get("phone_type"))),
						text(payload.get("carrier")),
						null,
						null,
						null),
				null);
	}

	/** Veriphone's type names mapped to the vocabulary used by the rest of the service. Unknown types become "unknown". */
	static String lineType(String veriphoneType) {
		if (veriphoneType == null) {
			return "unknown";
		}
		return switch (veriphoneType.toLowerCase(Locale.ROOT)) {
			case "mobile" -> "mobile";
			case "fixed_line" -> "landline";
			case "voip" -> "nonFixedVoip";
			case "toll_free" -> "tollFree";
			default -> "unknown";
		};
	}

	private static String text(Object value) {
		if (value == null) {
			return null;
		}
		String text = String.valueOf(value).trim();
		return text.isEmpty() ? null : text;
	}
}
