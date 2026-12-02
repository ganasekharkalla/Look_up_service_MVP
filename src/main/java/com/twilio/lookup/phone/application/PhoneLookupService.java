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
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Phone lookup flow: normalize, read the database, fall back to the provider, save provider results only.
 * A provider failure with an older record returns that record as stale; without one the failure propagates.
 *
 * <p>A request may ask for paid data packages ({@code fields}). A fresh stored record is served only if it already
 * holds every requested package; otherwise the provider is called.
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
		if (existing != null && !stalenessPolicy.isStale(existing.getCheckedAt()) && covers(existing, fields)) {
			return PhoneResponseAssembler.toResponse(existing, LookupSource.DATABASE, false);
		}
		// The saved result is replaced as a whole, so also ask for the packages it already holds; otherwise a request
		// for one package would drop another that was stored earlier.
		Set<String> packages = new TreeSet<>(fields);
		if (existing != null) {
			packages.addAll(storedPackages(existing));
		}
		try {
			ProviderPhoneResponse response = provider.lookup(number, List.copyOf(packages));
			PhoneLookup saved = repository.save(mapper.toEntity(number, response, existing));
			return PhoneResponseAssembler.toResponse(saved, LookupSource.PROVIDER, false);
		}
		catch (ProviderException ex) {
			if (existing == null) {
				throw ex;
			}
			log.warn("Provider failed for {}, returning stale record: {}", number, ex.getMessage());
			return PhoneResponseAssembler.toResponse(existing, LookupSource.DATABASE, true);
		}
	}

	/**
	 * Whether the stored record can answer a request for {@code fields}. A record for a number the provider called
	 * invalid has no packages and never will, so it always counts as covering the request. An unknown verdict (null)
	 * does not, because the packages still decide.
	 */
	private static boolean covers(PhoneLookup existing, List<String> fields) {
		return fields.isEmpty() || Boolean.FALSE.equals(existing.isValid())
				|| storedPackages(existing).containsAll(fields);
	}

	/**
	 * The paid packages the stored result already holds. A package counts as held when its object is present, even with
	 * an error code (which {@code packages} leaves out), so a package Twilio could not provide is not requested again
	 * on every lookup.
	 */
	private static Set<String> storedPackages(PhoneLookup entity) {
		Set<String> stored = new TreeSet<>();
		PhoneResult result = entity.getResult();
		if (result != null) {
			if (result.getLineTypeIntelligence() != null) {
				stored.add("line_type_intelligence");
			}
			if (result.getSmsPumpingRisk() != null) {
				stored.add("sms_pumping_risk");
			}
		}
		return stored;
	}
}
