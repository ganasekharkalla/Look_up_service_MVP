package com.twilio.lookup.phone.application;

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
import com.twilio.lookup.shared.concurrency.KeyLock;
import com.twilio.lookup.shared.freshness.StalenessPolicy;
import com.twilio.lookup.shared.provider.InvalidLookupException;
import com.twilio.lookup.shared.provider.ProviderException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Phone lookup flow: normalize, read the database, fall back to the provider, save provider results only.
 * A provider failure with an older record returns that record as stale; without one the failure propagates.
 *
 * <p>Freshness is tracked independently for Basic (document {@code checkedAt}) and each paid data package
 * ({@code packageCheckedAt}). A stored record is served from the database when Basic and every requested package are
 * present and fresh; otherwise the provider is called only for the missing or stale packages and the response is merged
 * into the stored record.
 */
@Service
public class PhoneLookupService {

	private static final Logger log = LoggerFactory.getLogger(PhoneLookupService.class);

	private final PhoneNormalizer normalizer;
	private final PhoneLookupRepository repository;
	private final StalenessPolicy stalenessPolicy;
	private final PhoneLookupProvider provider;
	private final PhoneProviderMapper mapper;
	private final KeyLock keyLock = new KeyLock();

	public PhoneLookupService(PhoneNormalizer normalizer, PhoneLookupRepository repository,
			StalenessPolicy stalenessPolicy, PhoneLookupProvider provider, PhoneProviderMapper mapper) {
		this.normalizer = normalizer;
		this.repository = repository;
		this.stalenessPolicy = stalenessPolicy;
		this.provider = provider;
		this.mapper = mapper;
	}

	public PhoneLookupResponse lookup(PhoneLookupRequest request) {
		String number = normalizer.normalize(request.phoneNumber(), request.countryCode())
				.orElseThrow(() -> new InvalidLookupException("Invalid phone number"));

		List<String> fields = request.fieldsOrEmpty();
		return keyLock.withLock(number, () -> lookupNormalized(number, fields));
	}

	private PhoneLookupResponse lookupNormalized(String number, List<String> fields) {
		PhoneLookup existing = repository.findById(number).orElse(null);
		if (existing == null) {
			return fetchAndSave(number, null, fields, fields);
		}

		boolean basicStale = existing.getCheckedAt() == null || stalenessPolicy.isStale(existing.getCheckedAt());
		if (!basicStale && Boolean.FALSE.equals(existing.isValid())) {
			// A fresh record the provider called invalid has no packages and never will, so do not refetch.
			return PhoneResponseAssembler.toResponse(existing, LookupSource.DATABASE, false, fields);
		}

		List<String> fieldsToFetch = missingOrStaleFields(existing, fields);
		if (!basicStale && fieldsToFetch.isEmpty()) {
			return PhoneResponseAssembler.toResponse(existing, LookupSource.DATABASE, false, fields);
		}
		return fetchAndSave(number, existing, fieldsToFetch, fields);
	}

	private PhoneLookupResponse fetchAndSave(String number, PhoneLookup existing, List<String> fieldsToFetch,
			List<String> requestedFields) {
		try {
			ProviderPhoneResponse response = provider.lookup(number, fieldsToFetch);
			PhoneLookup entity = mapper.toEntity(number, response, existing, fieldsToFetch);
			entity.setSource(provider.name());
			PhoneLookup saved = repository.save(entity);
			return PhoneResponseAssembler.toResponse(saved, LookupSource.PROVIDER, false, requestedFields);
		}
		catch (ProviderException ex) {
			if (existing == null) {
				throw ex;
			}
			log.warn("Provider failed for {}, returning stale record: {}", number, ex.getMessage());
			return PhoneResponseAssembler.toResponse(existing, LookupSource.DATABASE, true, requestedFields);
		}
	}

	/**
	 * Requested packages that are absent from the stored result or whose own freshness timestamp has expired. A package
	 * counts as held when its object is present, even with an error code (which {@code packages} leaves out), so a
	 * package Twilio could not provide is not requested again until that package's TTL elapses.
	 */
	private List<String> missingOrStaleFields(PhoneLookup existing, List<String> fields) {
		if (fields.isEmpty()) {
			return List.of();
		}
		List<String> needed = new ArrayList<>();
		for (String field : fields) {
			if (!hasPackage(existing, field) || isPackageStale(existing, field)) {
				needed.add(field);
			}
		}
		return List.copyOf(needed);
	}

	private boolean isPackageStale(PhoneLookup existing, String field) {
		Instant checkedAt = existing.checkedAtFor(field);
		return checkedAt == null || stalenessPolicy.isStale(checkedAt);
	}

	private static boolean hasPackage(PhoneLookup entity, String field) {
		PhoneResult result = entity.getResult();
		if (result == null) {
			return false;
		}
		return switch (field) {
			case "line_type_intelligence" -> result.getLineTypeIntelligence() != null;
			case "line_status" -> result.getLineStatus() != null;
			case "caller_name" -> result.getCallerName() != null;
			case "sim_swap" -> result.getSimSwap() != null;
			case "call_forwarding" -> result.getCallForwarding() != null;
			case "reassigned_number" -> result.getReassignedNumber() != null;
			case "sms_pumping_risk" -> result.getSmsPumpingRisk() != null;
			case "phone_number_quality_score" -> result.getPhoneNumberQualityScore() != null;
			default -> false;
		};
	}
}
