package com.twilio.lookup.phone.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.twilio.lookup.phone.api.PhoneLookupRequest;
import com.twilio.lookup.phone.api.PhoneLookupResponse;
import com.twilio.lookup.phone.domain.PhoneLookup;
import com.twilio.lookup.phone.domain.PhoneNormalizer;
import com.twilio.lookup.phone.domain.PhoneResult;
import com.twilio.lookup.phone.persistence.PhoneLookupRepository;
import com.twilio.lookup.phone.provider.PhoneLookupProvider;
import com.twilio.lookup.phone.provider.PhoneProviderMapper;
import com.twilio.lookup.phone.provider.ProviderPhoneResponse;
import com.twilio.lookup.shared.api.LookupSource;
import com.twilio.lookup.shared.api.LookupStatus;
import com.twilio.lookup.shared.freshness.StalenessPolicy;
import com.twilio.lookup.shared.provider.InvalidLookupException;
import com.twilio.lookup.shared.provider.PermanentProviderException;
import com.twilio.lookup.shared.provider.TransientProviderException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PhoneLookupServiceTests {

	private static final String NUMBER = "+14159929960";
	private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
	private static final PhoneLookupRequest REQUEST = new PhoneLookupRequest("(415) 992-9960", "US");

	@Mock PhoneLookupRepository repository;
	@Mock StalenessPolicy stalenessPolicy;
	@Mock PhoneLookupProvider provider;

	private PhoneLookupService service;

	@BeforeEach
	void setUp() {
		service = new PhoneLookupService(new PhoneNormalizer(), repository, stalenessPolicy, provider,
				new PhoneProviderMapper(Clock.fixed(NOW, ZoneOffset.UTC)));
	}

	private static ProviderPhoneResponse providerResponse(boolean valid) {
		return new ProviderPhoneResponse("1", "US", NUMBER, "(415) 992-9960", valid,
				valid ? List.of() : List.of("INVALID_LENGTH"),
				valid ? new ProviderPhoneResponse.LineTypeIntelligence("mobile", "Mock Wireless", "310", "260", null) : null,
				null);
	}

	private PhoneLookup stored() {
		PhoneLookup entity = new PhoneLookup();
		entity.setId(NUMBER);
		entity.setValid(true);
		entity.setCheckedAt(Instant.parse("2025-01-01T00:00:00Z"));
		return entity;
	}

	@Test
	void invalidInputNeverTouchesRepositoryOrProvider() {
		assertThatThrownBy(() -> service.lookup(new PhoneLookupRequest("12", "US")))
				.isInstanceOf(InvalidLookupException.class);
		verifyNoInteractions(repository, provider, stalenessPolicy);
	}

	@Test
	void freshRecordIsServedFromDatabase() {
		PhoneLookup entity = stored();
		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(entity.getCheckedAt())).thenReturn(false);

		PhoneLookupResponse response = service.lookup(REQUEST);

		assertThat(response.source()).isEqualTo(LookupSource.DATABASE);
		assertThat(response.stale()).isFalse();
		assertThat(response.status()).isEqualTo(LookupStatus.VALID);
		verifyNoInteractions(provider);
		verify(repository, never()).save(any());
	}

	@Test
	void missCallsProviderAndSaves() {
		when(repository.findById(NUMBER)).thenReturn(Optional.empty());
		when(provider.lookup(eq(NUMBER), anyList())).thenReturn(providerResponse(true));
		when(provider.name()).thenReturn("twilio-proxy");
		when(repository.save(any(PhoneLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		PhoneLookupResponse response = service.lookup(REQUEST);

		assertThat(response.source()).isEqualTo(LookupSource.PROVIDER);
		assertThat(response.stale()).isFalse();
		assertThat(response.normalizedNumber()).isEqualTo(NUMBER);
		assertThat(response.lineType()).isEqualTo("mobile");
		assertThat(response.carrier()).isEqualTo("Mock Wireless");
		assertThat(response.mobile()).isTrue();
		assertThat(response.packages()).containsExactly("line_type_intelligence");
		assertThat(response.checkedAt()).isEqualTo(NOW);
		verify(repository).save(argThat(saved -> "twilio-proxy".equals(saved.getSource())));
	}

	@Test
	void staleRecordIsRefreshedInPlace() {
		PhoneLookup entity = stored();
		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(any())).thenReturn(true);
		when(provider.lookup(eq(NUMBER), anyList())).thenReturn(providerResponse(true));
		when(repository.save(any(PhoneLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		PhoneLookupResponse response = service.lookup(REQUEST);

		assertThat(response.source()).isEqualTo(LookupSource.PROVIDER);
		assertThat(response.checkedAt()).isEqualTo(NOW);
		verify(repository).save(entity);
	}

	@Test
	void providerFailureWithStaleRecordReturnsStale() {
		PhoneLookup entity = stored();
		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(any())).thenReturn(true);
		when(provider.lookup(eq(NUMBER), anyList())).thenThrow(new TransientProviderException("down"));

		PhoneLookupResponse response = service.lookup(REQUEST);

		assertThat(response.source()).isEqualTo(LookupSource.DATABASE);
		assertThat(response.stale()).isTrue();
		verify(repository, never()).save(any());
	}

	@Test
	void providerFailureWithoutRecordRethrowsAndSavesNothing() {
		when(repository.findById(NUMBER)).thenReturn(Optional.empty());
		when(provider.lookup(eq(NUMBER), anyList())).thenThrow(new PermanentProviderException("rejected"));

		assertThatThrownBy(() -> service.lookup(REQUEST)).isInstanceOf(PermanentProviderException.class);
		verify(repository, never()).save(any());
	}

	@Test
	void providerInvalidVerdictIsStoredAsInvalid() {
		when(repository.findById(NUMBER)).thenReturn(Optional.empty());
		when(provider.lookup(eq(NUMBER), anyList())).thenReturn(providerResponse(false));
		when(repository.save(any(PhoneLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		PhoneLookupResponse response = service.lookup(REQUEST);

		assertThat(response.status()).isEqualTo(LookupStatus.INVALID);
		assertThat(response.valid()).isFalse();
		assertThat(response.lineType()).isNull();
		assertThat(response.validationErrors()).containsExactly("INVALID_LENGTH");
		verify(repository).save(any(PhoneLookup.class));
	}

	private static final String LINE_TYPE = "line_type_intelligence";
	private static final String SMS_RISK = "sms_pumping_risk";

	private static ProviderPhoneResponse basicOnlyResponse(boolean valid) {
		return new ProviderPhoneResponse("1", "US", NUMBER, "(415) 992-9960", valid,
				valid ? List.of() : List.of("INVALID_LENGTH"), null, null);
	}

	private static ProviderPhoneResponse smsRiskOnlyResponse() {
		return new ProviderPhoneResponse("1", "US", NUMBER, "(415) 992-9960", true, List.of(),
				null, null, null, null, null, null,
				new ProviderPhoneResponse.SmsPumpingRisk("low", false, null, false, 7, null),
				null, null);
	}

	private PhoneLookup storedWithLineType() {
		PhoneLookup entity = stored();
		PhoneResult result = new PhoneResult();
		PhoneResult.LineTypeIntelligence line = new PhoneResult.LineTypeIntelligence();
		line.setType("mobile");
		line.setCarrierName("Mock Wireless");
		result.setLineTypeIntelligence(line);
		entity.setMobile(true);
		entity.setPackages(new ArrayList<>(List.of(LINE_TYPE)));
		entity.setResult(result);
		return entity;
	}

	@Test
	void requestedFieldsAreSentToTheProviderSortedWithoutDuplicates() {
		when(repository.findById(NUMBER)).thenReturn(Optional.empty());
		when(provider.lookup(NUMBER, List.of(LINE_TYPE, SMS_RISK))).thenReturn(providerResponse(true));
		when(repository.save(any(PhoneLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		PhoneLookupResponse response = service.lookup(
				new PhoneLookupRequest("(415) 992-9960", "US", java.util.Arrays.asList(SMS_RISK, LINE_TYPE, null, SMS_RISK)));

		assertThat(response.source()).isEqualTo(LookupSource.PROVIDER);
		verify(provider).lookup(NUMBER, List.of(LINE_TYPE, SMS_RISK));
	}

	@Test
	void freshRecordHoldingTheRequestedFieldsIsServedFromDatabase() {
		PhoneLookup entity = storedWithLineType();
		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(entity.getCheckedAt())).thenReturn(false);

		PhoneLookupResponse response = service.lookup(
				new PhoneLookupRequest("(415) 992-9960", "US", List.of(LINE_TYPE)));

		assertThat(response.source()).isEqualTo(LookupSource.DATABASE);
		verifyNoInteractions(provider);
	}

	@Test
	void freshRecordMissingARequestedFieldCallsProviderOnlyForMissingField() {
		Instant lineCheckedAt = Instant.parse("2025-12-15T00:00:00Z");
		PhoneLookup entity = storedWithLineType();
		entity.setCheckedAt(lineCheckedAt);
		entity.getPackageCheckedAt().put(LINE_TYPE, lineCheckedAt);
		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(lineCheckedAt)).thenReturn(false);
		when(provider.lookup(NUMBER, List.of(SMS_RISK))).thenReturn(smsRiskOnlyResponse());
		when(repository.save(any(PhoneLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		PhoneLookupResponse response = service.lookup(
				new PhoneLookupRequest("(415) 992-9960", "US", List.of(SMS_RISK)));

		assertThat(response.source()).isEqualTo(LookupSource.PROVIDER);
		assertThat(response.mobile()).isTrue();
		assertThat(response.lineType()).isEqualTo("mobile");
		assertThat(response.smsPumpingRisk().carrierRiskCategory()).isEqualTo("low");
		assertThat(response.packages()).containsExactly(LINE_TYPE, SMS_RISK);
		assertThat(response.checkedAt()).isEqualTo(NOW);
		assertThat(entity.getPackageCheckedAt())
				.containsEntry(LINE_TYPE, lineCheckedAt)
				.containsEntry(SMS_RISK, NOW);
		verify(provider).lookup(NUMBER, List.of(SMS_RISK));
		verify(repository).save(entity);
	}

	@Test
	void legacyDocumentBackfillsUnfetchedPackageTimestampOnPartialFetch() {
		Instant legacyTime = Instant.parse("2025-12-10T00:00:00Z");
		PhoneLookup entity = storedWithLineType();
		entity.setCheckedAt(legacyTime);
		// Legacy document: packageCheckedAt is empty even though line_type_intelligence is stored.
		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(legacyTime)).thenReturn(false);
		when(provider.lookup(NUMBER, List.of(SMS_RISK))).thenReturn(smsRiskOnlyResponse());
		when(repository.save(any(PhoneLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		service.lookup(new PhoneLookupRequest("(415) 992-9960", "US", List.of(SMS_RISK)));

		assertThat(entity.getCheckedAt()).isEqualTo(NOW);
		assertThat(entity.getPackageCheckedAt())
				.containsEntry(LINE_TYPE, legacyTime)
				.containsEntry(SMS_RISK, NOW);
	}

	@Test
	void mixedPackageFreshnessCallsProviderOnlyForStalePackage() {
		Instant freshTime = Instant.parse("2025-12-20T00:00:00Z");
		Instant staleTime = Instant.parse("2025-11-01T00:00:00Z");
		PhoneLookup entity = storedWithLineType();
		PhoneResult.SmsPumpingRisk oldRisk = new PhoneResult.SmsPumpingRisk();
		oldRisk.setCarrierRiskCategory("high");
		entity.getResult().setSmsPumpingRisk(oldRisk);
		entity.setCheckedAt(freshTime);
		entity.getPackageCheckedAt().put(LINE_TYPE, freshTime);
		entity.getPackageCheckedAt().put(SMS_RISK, staleTime);

		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(freshTime)).thenReturn(false);
		when(stalenessPolicy.isStale(staleTime)).thenReturn(true);
		when(provider.lookup(NUMBER, List.of(SMS_RISK))).thenReturn(smsRiskOnlyResponse());
		when(repository.save(any(PhoneLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		PhoneLookupResponse response = service.lookup(
				new PhoneLookupRequest("(415) 992-9960", "US", List.of(LINE_TYPE, SMS_RISK)));

		assertThat(response.source()).isEqualTo(LookupSource.PROVIDER);
		assertThat(response.lineType()).isEqualTo("mobile");
		assertThat(response.smsPumpingRisk().carrierRiskCategory()).isEqualTo("low");
		// Oldest among Basic (NOW), LTI (freshTime), SMS (NOW) is freshTime.
		assertThat(response.checkedAt()).isEqualTo(freshTime);
		assertThat(entity.getPackageCheckedAt())
				.containsEntry(LINE_TYPE, freshTime)
				.containsEntry(SMS_RISK, NOW);
		verify(provider).lookup(NUMBER, List.of(SMS_RISK));
	}

	@Test
	void databaseHitResponseCheckedAtIsOldestRequestedPackage() {
		Instant ltiTime = Instant.parse("2025-12-10T00:00:00Z");
		Instant smsTime = Instant.parse("2025-12-25T00:00:00Z");
		PhoneLookup entity = storedWithLineType();
		PhoneResult.SmsPumpingRisk risk = new PhoneResult.SmsPumpingRisk();
		risk.setCarrierRiskCategory("low");
		entity.getResult().setSmsPumpingRisk(risk);
		entity.setCheckedAt(smsTime);
		entity.getPackageCheckedAt().put(LINE_TYPE, ltiTime);
		entity.getPackageCheckedAt().put(SMS_RISK, smsTime);

		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(any())).thenReturn(false);

		PhoneLookupResponse both = service.lookup(
				new PhoneLookupRequest("(415) 992-9960", "US", List.of(LINE_TYPE, SMS_RISK)));
		PhoneLookupResponse smsOnly = service.lookup(
				new PhoneLookupRequest("(415) 992-9960", "US", List.of(SMS_RISK)));
		PhoneLookupResponse basicOnly = service.lookup(REQUEST);

		assertThat(both.checkedAt()).isEqualTo(ltiTime);
		assertThat(smsOnly.checkedAt()).isEqualTo(smsTime);
		assertThat(basicOnly.checkedAt()).isEqualTo(smsTime);
		verifyNoInteractions(provider);
	}

	@Test
	void recordForAnInvalidNumberIsNotRefetchedForMissingFields() {
		PhoneLookup entity = stored();
		entity.setValid(false);
		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(entity.getCheckedAt())).thenReturn(false);

		PhoneLookupResponse response = service.lookup(
				new PhoneLookupRequest("(415) 992-9960", "US", List.of(SMS_RISK)));

		assertThat(response.source()).isEqualTo(LookupSource.DATABASE);
		verifyNoInteractions(provider);
	}

	@Test
	void aPackageStoredWithAnErrorCodeCountsAsHeld() {
		PhoneLookup entity = stored();
		PhoneResult result = new PhoneResult();
		PhoneResult.SmsPumpingRisk risk = new PhoneResult.SmsPumpingRisk();
		risk.setErrorCode(60607);
		result.setSmsPumpingRisk(risk);
		entity.setResult(result);
		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(entity.getCheckedAt())).thenReturn(false);

		PhoneLookupResponse response = service.lookup(
				new PhoneLookupRequest("(415) 992-9960", "US", List.of(SMS_RISK)));

		assertThat(response.source()).isEqualTo(LookupSource.DATABASE);
		verifyNoInteractions(provider);
	}

	@Test
	void erroredPackageIsRefetchedOnceItsOwnTimestampExpires() {
		Instant freshBasic = Instant.parse("2025-12-25T00:00:00Z");
		Instant staleError = Instant.parse("2025-11-01T00:00:00Z");
		PhoneLookup entity = stored();
		entity.setCheckedAt(freshBasic);
		PhoneResult result = new PhoneResult();
		PhoneResult.SmsPumpingRisk risk = new PhoneResult.SmsPumpingRisk();
		risk.setErrorCode(60607);
		result.setSmsPumpingRisk(risk);
		entity.setResult(result);
		entity.getPackageCheckedAt().put(SMS_RISK, staleError);

		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(freshBasic)).thenReturn(false);
		when(stalenessPolicy.isStale(staleError)).thenReturn(true);
		when(provider.lookup(NUMBER, List.of(SMS_RISK))).thenReturn(smsRiskOnlyResponse());
		when(repository.save(any(PhoneLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		PhoneLookupResponse response = service.lookup(
				new PhoneLookupRequest("(415) 992-9960", "US", List.of(SMS_RISK)));

		assertThat(response.source()).isEqualTo(LookupSource.PROVIDER);
		assertThat(response.smsPumpingRisk().carrierRiskCategory()).isEqualTo("low");
		assertThat(entity.getPackageCheckedAt()).containsEntry(SMS_RISK, NOW);
		verify(provider).lookup(NUMBER, List.of(SMS_RISK));
	}

	@Test
	void staleBasicRefreshDoesNotRefetchStoredPackagesAndPreservesThem() {
		Instant oldBasic = Instant.parse("2025-11-01T00:00:00Z");
		Instant freshLti = Instant.parse("2025-12-20T00:00:00Z");
		PhoneLookup entity = storedWithLineType();
		entity.setCheckedAt(oldBasic);
		entity.getPackageCheckedAt().put(LINE_TYPE, freshLti);
		when(repository.findById(NUMBER)).thenReturn(Optional.of(entity));
		when(stalenessPolicy.isStale(oldBasic)).thenReturn(true);
		when(provider.lookup(NUMBER, List.of())).thenReturn(basicOnlyResponse(true));
		when(repository.save(any(PhoneLookup.class))).thenAnswer(inv -> inv.getArgument(0));

		PhoneLookupResponse response = service.lookup(REQUEST);

		assertThat(response.source()).isEqualTo(LookupSource.PROVIDER);
		assertThat(response.checkedAt()).isEqualTo(NOW);
		assertThat(response.mobile()).isTrue();
		assertThat(response.lineType()).isEqualTo("mobile");
		assertThat(response.packages()).containsExactly(LINE_TYPE);
		assertThat(entity.getPackageCheckedAt()).containsEntry(LINE_TYPE, freshLti);
		verify(provider).lookup(NUMBER, List.of());
	}

	@Test
	void concurrentRequestsForSameNumberCallProviderOnce() throws Exception {
		AtomicReference<PhoneLookup> store = new AtomicReference<>();
		when(repository.findById(NUMBER)).thenAnswer(inv -> Optional.ofNullable(store.get()));
		when(stalenessPolicy.isStale(NOW)).thenReturn(false);
		when(provider.lookup(eq(NUMBER), anyList())).thenAnswer(inv -> {
			Thread.sleep(25);
			return providerResponse(true);
		});
		when(repository.save(any(PhoneLookup.class))).thenAnswer(inv -> {
			PhoneLookup saved = inv.getArgument(0);
			store.set(saved);
			return saved;
		});

		int threads = 8;
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch start = new CountDownLatch(1);
		List<PhoneLookupResponse> responses = new ArrayList<>();

		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Future<PhoneLookupResponse>> futures = new ArrayList<>();
			for (int i = 0; i < threads; i++) {
				PhoneLookupRequest req = (i % 2 == 0)
						? REQUEST
						: new PhoneLookupRequest("+14159929960", null);
				futures.add(pool.submit(() -> {
					ready.countDown();
					assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
					return service.lookup(req);
				}));
			}
			assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			for (Future<PhoneLookupResponse> future : futures) {
				responses.add(future.get(5, TimeUnit.SECONDS));
			}
		}
		finally {
			pool.shutdownNow();
		}

		verify(provider, times(1)).lookup(eq(NUMBER), anyList());
		verify(repository, times(1)).save(any(PhoneLookup.class));
		assertThat(responses).filteredOn(r -> r.source() == LookupSource.PROVIDER).hasSize(1);
		assertThat(responses).filteredOn(r -> r.source() == LookupSource.DATABASE).hasSize(threads - 1);
	}
}
