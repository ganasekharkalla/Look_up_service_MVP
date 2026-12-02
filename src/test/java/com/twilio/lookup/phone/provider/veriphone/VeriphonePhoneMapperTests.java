package com.twilio.lookup.phone.provider.veriphone;

import static org.assertj.core.api.Assertions.assertThat;

import com.twilio.lookup.phone.provider.ProviderPhoneResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VeriphonePhoneMapperTests {

	private final VeriphonePhoneMapper mapper = new VeriphonePhoneMapper();

	@Test
	void mapsASuccessfulIndianMobile() {
		ProviderPhoneResponse response = mapper.toProviderResponse(Map.of(
				"status", "success",
				"phone", "+919876543210",
				"phone_valid", true,
				"phone_type", "mobile",
				"country_code", "IN",
				"country_prefix", "91",
				"local_number", "098765 43210",
				"e164", "+919876543210",
				"carrier", "Airtel"));

		assertThat(response.callingCountryCode()).isEqualTo("91");
		assertThat(response.countryCode()).isEqualTo("IN");
		assertThat(response.phoneNumber()).isEqualTo("+919876543210");
		assertThat(response.nationalFormat()).isEqualTo("098765 43210");
		assertThat(response.valid()).isTrue();
		assertThat(response.validationErrors()).isEmpty();
		assertThat(response.lineTypeIntelligence().type()).isEqualTo("mobile");
		assertThat(response.lineTypeIntelligence().carrierName()).isEqualTo("Airtel");
		assertThat(response.lineStatus()).isNull();
		assertThat(response.simSwap()).isNull();
		assertThat(response.url()).isNull();
	}

	@Test
	void mapsVeriphoneTypesToTheServiceVocabulary() {
		assertThat(VeriphonePhoneMapper.lineType("mobile")).isEqualTo("mobile");
		assertThat(VeriphonePhoneMapper.lineType("fixed_line")).isEqualTo("landline");
		assertThat(VeriphonePhoneMapper.lineType("voip")).isEqualTo("nonFixedVoip");
		assertThat(VeriphonePhoneMapper.lineType("toll_free")).isEqualTo("tollFree");
		assertThat(VeriphonePhoneMapper.lineType("premium_rate")).isEqualTo("unknown");
		assertThat(VeriphonePhoneMapper.lineType(null)).isEqualTo("unknown");
	}

	@Test
	void invalidNumberIsMappedAsInvalidAndFallsBackToThePhoneField() {
		ProviderPhoneResponse response = mapper.toProviderResponse(Map.of(
				"status", "success",
				"phone", "+1415",
				"phone_valid", false,
				"phone_type", "unknown"));

		assertThat(response.valid()).isFalse();
		assertThat(response.phoneNumber()).isEqualTo("+1415");
		assertThat(response.lineTypeIntelligence().carrierName()).isNull();
	}
}
