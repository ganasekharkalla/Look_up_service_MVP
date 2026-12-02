package com.twilio.lookup.phone.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.twilio.lookup.phone.api.PhoneBatchItem;
import com.twilio.lookup.phone.api.PhoneBatchResponse;
import com.twilio.lookup.phone.api.PhoneLookupRequest;
import com.twilio.lookup.phone.api.PhoneLookupResponse;
import com.twilio.lookup.phone.domain.PhoneLookup;
import com.twilio.lookup.shared.api.LookupSource;
import com.twilio.lookup.shared.provider.InvalidLookupException;
import com.twilio.lookup.shared.provider.PermanentProviderException;
import com.twilio.lookup.shared.provider.TransientProviderException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PhoneBatchServiceTests {

	@Mock
	PhoneLookupService phoneLookupService;

	private PhoneBatchService service;

	@BeforeEach
	void setUp() {
		service = new PhoneBatchService(phoneLookupService);
	}

	@Test
	void rejectsFewerThanTenBeforeAnyLookup() {
		assertThatThrownBy(() -> service.lookupAll(requests(9)))
				.isInstanceOf(InvalidLookupException.class)
				.hasMessageContaining("between 10 and 20");
		verifyNoInteractions(phoneLookupService);
	}

	@Test
	void rejectsMoreThanTwentyBeforeAnyLookup() {
		assertThatThrownBy(() -> service.lookupAll(requests(21)))
				.isInstanceOf(InvalidLookupException.class)
				.hasMessageContaining("Received: 21");
		verifyNoInteractions(phoneLookupService);
	}

	@Test
	void eachItemGetsItsOwnOutcomeAndProviderErrorsAreGeneric() {
		List<PhoneLookupRequest> requests = requests(10);
		when(phoneLookupService.lookup(requests.get(0)))
				.thenThrow(new InvalidLookupException("Invalid phone number: bad"));
		when(phoneLookupService.lookup(requests.get(1)))
				.thenThrow(new TransientProviderException("HTTP 500 with raw provider detail"));
		when(phoneLookupService.lookup(requests.get(2)))
				.thenThrow(new PermanentProviderException("HTTP 400 with raw provider detail"));
		for (int i = 3; i < requests.size(); i++) {
			when(phoneLookupService.lookup(requests.get(i))).thenReturn(response("+1415992996" + i));
		}

		PhoneBatchResponse response = service.lookupAll(requests);

		assertThat(response.count()).isEqualTo(10);
		assertThat(response.results()).hasSize(10);

		PhoneBatchItem invalid = response.results().get(0);
		assertThat(invalid.outcome()).isEqualTo("ERROR");
		assertThat(invalid.status()).isEqualTo(400);
		assertThat(invalid.message()).isEqualTo("Invalid phone number: bad");

		PhoneBatchItem transientFailure = response.results().get(1);
		assertThat(transientFailure.status()).isEqualTo(503);
		assertThat(transientFailure.message()).isEqualTo(PhoneBatchService.TRANSIENT_MESSAGE);

		PhoneBatchItem permanentFailure = response.results().get(2);
		assertThat(permanentFailure.status()).isEqualTo(502);
		assertThat(permanentFailure.message()).isEqualTo(PhoneBatchService.PERMANENT_MESSAGE);

		PhoneBatchItem success = response.results().get(3);
		assertThat(success.outcome()).isEqualTo("SUCCESS");
		assertThat(success.status()).isEqualTo(200);
		assertThat(success.lookup().normalizedNumber()).isEqualTo("+14159929963");
		assertThat(success.input()).isEqualTo("9000000003");
	}

	@Test
	void parsesHeaderBomCommentsAndMissingRegions() {
		String csv = "\uFEFFphone,region\n"
				+ "9876543210,IN\n"
				+ "+14155552671,US\n"
				+ "\n"
				+ "# a comment line\n"
				+ "2025550123,none\n"
				+ "4155550100,null\n";

		List<PhoneLookupRequest> parsed = service.parseUpload(csv);

		assertThat(parsed).hasSize(4);
		assertThat(parsed.get(0)).isEqualTo(new PhoneLookupRequest("9876543210", "IN"));
		assertThat(parsed.get(1)).isEqualTo(new PhoneLookupRequest("+14155552671", "US"));
		assertThat(parsed.get(2)).isEqualTo(new PhoneLookupRequest("2025550123", null));
		assertThat(parsed.get(3)).isEqualTo(new PhoneLookupRequest("4155550100", null));
	}

	@Test
	void acceptsCsvAndTxtOnly() {
		service.requireSupportedFile("numbers.CSV");
		service.requireSupportedFile("numbers.txt");

		assertThatThrownBy(() -> service.requireSupportedFile("numbers.xlsx"))
				.isInstanceOf(InvalidLookupException.class)
				.hasMessageContaining(".csv and .txt");
	}

	private static List<PhoneLookupRequest> requests(int count) {
		List<PhoneLookupRequest> requests = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			requests.add(new PhoneLookupRequest("900000000" + i, "IN"));
		}
		return requests;
	}

	/** Builds a real response through the same assembler the service uses. */
	private static PhoneLookupResponse response(String e164) {
		PhoneLookup entity = new PhoneLookup();
		entity.setId(e164);
		entity.setValid(true);
		entity.setCheckedAt(Instant.parse("2026-01-01T00:00:00Z"));
		return PhoneResponseAssembler.toResponse(entity, LookupSource.PROVIDER, false);
	}
}
