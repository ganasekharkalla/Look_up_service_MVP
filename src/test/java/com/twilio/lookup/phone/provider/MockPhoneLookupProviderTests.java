package com.twilio.lookup.phone.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.twilio.lookup.config.ProviderProperties;
import com.twilio.lookup.shared.provider.MockFailureSimulator;
import com.twilio.lookup.shared.provider.PermanentProviderException;
import com.twilio.lookup.shared.provider.TransientProviderException;
import java.util.List;
import org.junit.jupiter.api.Test;

class MockPhoneLookupProviderTests {

	private static MockPhoneLookupProvider provider(double failure, double permanent) {
		return new MockPhoneLookupProvider(new MockFailureSimulator(new ProviderProperties(5000,
				new ProviderProperties.Retry(3, 1, 2.0), new ProviderProperties.Mock(failure, permanent, 0))));
	}

	@Test
	void basicLookupIsValidAndCarriesNoPackages() {
		ProviderPhoneResponse response = provider(0, 0).lookup("+14159929960");

		assertThat(response.valid()).isTrue();
		assertThat(response.countryCode()).isEqualTo("US");
		assertThat(response.callingCountryCode()).isEqualTo("1");
		assertThat(response.lineTypeIntelligence()).isNull();
		assertThat(response.lineStatus()).isNull();
		assertThat(response.callerName()).isNull();
		assertThat(response.simSwap()).isNull();
		assertThat(response.callForwarding()).isNull();
		assertThat(response.reassignedNumber()).isNull();
		assertThat(response.smsPumpingRisk()).isNull();
		assertThat(response.phoneNumberQualityScore()).isNull();
	}

	@Test
	void requestedPackagesAreFilledAndTheRestStayNull() {
		ProviderPhoneResponse response = provider(0, 0).lookup("+14159929960",
				List.of("line_type_intelligence", "sms_pumping_risk"));

		assertThat(response.lineTypeIntelligence().type()).isEqualTo("mobile");
		assertThat(response.smsPumpingRisk()).isNotNull();
		assertThat(response.lineStatus()).isNull();
		assertThat(response.simSwap()).isNull();
		assertThat(response.phoneNumberQualityScore()).isNull();
	}

	@Test
	void sameInputGivesTheSameAnswer() {
		MockPhoneLookupProvider phone = provider(0, 0);
		List<String> fields = List.of("sms_pumping_risk");

		assertThat(phone.lookup("+14159929960", fields)).isEqualTo(phone.lookup("+14159929960", fields));
	}

	@Test
	void invalidNumberHasNoLineType() {
		ProviderPhoneResponse response = provider(0, 0).lookup("+141599299600");

		assertThat(response.valid()).isFalse();
		assertThat(response.validationErrors()).isNotEmpty();
		assertThat(response.lineTypeIntelligence()).isNull();
	}

	@Test
	void failureRateThrowsTransient() {
		assertThatThrownBy(() -> provider(1.0, 0).lookup("+14159929960")).isInstanceOf(TransientProviderException.class);
	}

	@Test
	void permanentFailureRateThrowsPermanent() {
		assertThatThrownBy(() -> provider(0, 1.0).lookup("+14159929960")).isInstanceOf(PermanentProviderException.class);
	}
}
