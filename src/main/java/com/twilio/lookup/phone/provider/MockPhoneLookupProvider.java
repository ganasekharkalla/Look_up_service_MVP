package com.twilio.lookup.phone.provider;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.Phonenumber.PhoneNumber;
import com.twilio.lookup.shared.provider.MockFailureSimulator;
import com.twilio.lookup.shared.provider.ProviderQualifiers;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Twilio-shaped mock. Numbers that libphonenumber considers valid get {@code valid=true}. Like the real proxy, it fills
 * in only the data packages named in {@code fields}; a Basic lookup (no fields) carries none. Values derive from the
 * number, so the same input always gives the same answer.
 */
@Component
@Profile("!veriphone & !twilio")
@Qualifier(ProviderQualifiers.DELEGATE)
public class MockPhoneLookupProvider implements PhoneLookupProvider {

	private static final List<String> CARRIERS = List.of("Mock Wireless", "Example Telecom", "Sample Mobile");
	private static final String LINE_TYPE = "line_type_intelligence";
	private static final String SMS_PUMPING = "sms_pumping_risk";

	private final PhoneNumberUtil phoneUtil = PhoneNumberUtil.getInstance();
	private final MockFailureSimulator simulator;

	MockPhoneLookupProvider(MockFailureSimulator simulator) {
		this.simulator = simulator;
	}

	/**
	 * Only the packages named in {@code fields} are filled in. Every other package stays null, as it does from the proxy.
	 */
	@Override
	public String name() {
		return "mock";
	}

	@Override
	public ProviderPhoneResponse lookup(String normalizedNumber, List<String> fields) {
		simulator.simulate();
		String url = "https://lookups.twilio.com/v2/PhoneNumbers/" + normalizedNumber;
		PhoneNumber number;
		try {
			number = phoneUtil.parse(normalizedNumber, null);
		}
		catch (NumberParseException ex) {
			return invalid(normalizedNumber, url, "NOT_A_NUMBER");
		}
		if (!phoneUtil.isValidNumber(number)) {
			return invalid(normalizedNumber, url, "INVALID_LENGTH");
		}

		Set<String> requested = fields == null ? Set.of() : new HashSet<>(fields);
		String region = phoneUtil.getRegionCodeForNumber(number);
		int seed = Math.floorMod(normalizedNumber.hashCode(), 1000);
		String carrier = CARRIERS.get(seed % CARRIERS.size());
		return new ProviderPhoneResponse(
				String.valueOf(number.getCountryCode()),
				region,
				normalizedNumber,
				phoneUtil.format(number, PhoneNumberUtil.PhoneNumberFormat.NATIONAL),
				true,
				List.of(),
				requested.contains(LINE_TYPE)
						? new ProviderPhoneResponse.LineTypeIntelligence(lineType(number), carrier, "310", "260", null)
						: null,
				null,
				null,
				null,
				null,
				null,
				requested.contains(SMS_PUMPING)
						? new ProviderPhoneResponse.SmsPumpingRisk("low", false, null, false, 5 + seed % 20, null)
						: null,
				null,
				url);
	}

	private ProviderPhoneResponse invalid(String number, String url, String reason) {
		return new ProviderPhoneResponse(null, null, number, null, false, List.of(reason), null, url);
	}

	private String lineType(PhoneNumber number) {
		return switch (phoneUtil.getNumberType(number)) {
			case MOBILE, FIXED_LINE_OR_MOBILE -> "mobile";
			case FIXED_LINE -> "landline";
			case VOIP -> "nonFixedVoip";
			case TOLL_FREE -> "tollFree";
			default -> "unknown";
		};
	}
}
