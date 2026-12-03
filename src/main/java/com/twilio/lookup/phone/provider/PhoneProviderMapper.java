package com.twilio.lookup.phone.provider;

import com.twilio.lookup.phone.domain.PhoneLookup;
import com.twilio.lookup.phone.domain.PhoneResult;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

/**
 * Turns a {@link ProviderPhoneResponse} into the stored {@link PhoneLookup}, merging newly fetched packages into any
 * existing record so unfetched packages and their freshness timestamps are preserved. The provider's {@code url} is
 * not stored.
 */
@Component
public class PhoneProviderMapper {

	private final Clock clock;

	public PhoneProviderMapper(Clock clock) {
		this.clock = clock;
	}

	/** Maps a provider response without an explicit fetched-fields list; every non-null package in the response is stored. */
	public PhoneLookup toEntity(String normalizedNumber, ProviderPhoneResponse response, PhoneLookup existingOrNull) {
		return toEntity(normalizedNumber, response, existingOrNull, List.of());
	}

	/**
	 * Updates {@code existingOrNull} in place (keeping {@code createdAt} and {@code version}) or creates a new entity.
	 * Basic fields and the document-level {@code checkedAt} are always refreshed. Only packages returned in
	 * {@code response} or listed in {@code fetchedFields} are updated; other stored packages and their
	 * {@code packageCheckedAt} entries stay untouched.
	 *
	 * @param normalizedNumber E.164 number, used as the id
	 * @param response         provider answer
	 * @param existingOrNull   the stored record to update in place, or null
	 * @param fetchedFields    Twilio snake_case package names requested on this provider call
	 */
	public PhoneLookup toEntity(String normalizedNumber, ProviderPhoneResponse response, PhoneLookup existingOrNull,
			List<String> fetchedFields) {
		PhoneLookup entity = existingOrNull != null ? existingOrNull : new PhoneLookup();
		Instant now = clock.instant();
		Set<String> fetched = fetchedFields == null ? Set.of() : new HashSet<>(fetchedFields);

		PhoneResult result = existingOrNull != null && existingOrNull.getResult() != null
				? existingOrNull.getResult()
				: new PhoneResult();
		Map<String, Instant> packageCheckedAt = existingOrNull != null && existingOrNull.getPackageCheckedAt() != null
				? new LinkedHashMap<>(existingOrNull.getPackageCheckedAt())
				: new LinkedHashMap<>();

		if (existingOrNull != null && existingOrNull.getCheckedAt() != null) {
			backfillLegacyTimestamps(result, existingOrNull.getCheckedAt(), packageCheckedAt);
		}

		result.setCallingCountryCode(response.callingCountryCode());
		result.setCountryCode(response.countryCode());
		result.setNationalFormat(response.nationalFormat());
		result.setValidationErrors(response.validationErrors() != null ? new ArrayList<>(response.validationErrors()) : new ArrayList<>());

		mergePackage("line_type_intelligence", lineType(response.lineTypeIntelligence()),
				fetched.contains("line_type_intelligence"), now, packageCheckedAt, result::setLineTypeIntelligence);
		mergePackage("line_status", lineStatus(response.lineStatus()),
				fetched.contains("line_status"), now, packageCheckedAt, result::setLineStatus);
		mergePackage("caller_name", callerName(response.callerName()),
				fetched.contains("caller_name"), now, packageCheckedAt, result::setCallerName);
		mergePackage("sim_swap", simSwap(response.simSwap()),
				fetched.contains("sim_swap"), now, packageCheckedAt, result::setSimSwap);
		mergePackage("call_forwarding", callForwarding(response.callForwarding()),
				fetched.contains("call_forwarding"), now, packageCheckedAt, result::setCallForwarding);
		mergePackage("reassigned_number", reassignedNumber(response.reassignedNumber()),
				fetched.contains("reassigned_number"), now, packageCheckedAt, result::setReassignedNumber);
		mergePackage("sms_pumping_risk", smsPumpingRisk(response.smsPumpingRisk()),
				fetched.contains("sms_pumping_risk"), now, packageCheckedAt, result::setSmsPumpingRisk);
		mergePackage("phone_number_quality_score",
				response.phoneNumberQualityScore() != null ? new LinkedHashMap<>(response.phoneNumberQualityScore()) : null,
				fetched.contains("phone_number_quality_score"), now, packageCheckedAt, result::setPhoneNumberQualityScore);

		entity.setId(normalizedNumber);
		entity.setChannel("phone");
		entity.setSource("phone-proxy");
		entity.setCheckedAt(now);
		entity.setPackageCheckedAt(packageCheckedAt);
		entity.setValid(response.valid());
		if (fetched.contains("line_type_intelligence") || response.lineTypeIntelligence() != null) {
			PhoneResult.LineTypeIntelligence mergedLine = result.getLineTypeIntelligence();
			entity.setMobile(mergedLine != null && "mobile".equals(mergedLine.getType()));
		}
		else if (existingOrNull == null) {
			entity.setMobile(false);
		}
		entity.setPackages(packages(result));
		entity.setResult(result);
		return entity;
	}

	/**
	 * Backfills {@code packageCheckedAt} from the previous document-level {@code checkedAt} for legacy documents saved
	 * before per-package timestamps existed, so updating Basic {@code checkedAt} does not make old packages look fresh.
	 */
	private static void backfillLegacyTimestamps(PhoneResult result, Instant previousCheckedAt,
			Map<String, Instant> packageCheckedAt) {
		if (result.getLineTypeIntelligence() != null) packageCheckedAt.putIfAbsent("line_type_intelligence", previousCheckedAt);
		if (result.getLineStatus() != null) packageCheckedAt.putIfAbsent("line_status", previousCheckedAt);
		if (result.getCallerName() != null) packageCheckedAt.putIfAbsent("caller_name", previousCheckedAt);
		if (result.getSimSwap() != null) packageCheckedAt.putIfAbsent("sim_swap", previousCheckedAt);
		if (result.getCallForwarding() != null) packageCheckedAt.putIfAbsent("call_forwarding", previousCheckedAt);
		if (result.getReassignedNumber() != null) packageCheckedAt.putIfAbsent("reassigned_number", previousCheckedAt);
		if (result.getSmsPumpingRisk() != null) packageCheckedAt.putIfAbsent("sms_pumping_risk", previousCheckedAt);
		if (result.getPhoneNumberQualityScore() != null) packageCheckedAt.putIfAbsent("phone_number_quality_score", previousCheckedAt);
	}

	private static <T> void mergePackage(String name, T incoming, boolean wasFetched, Instant now,
			Map<String, Instant> packageCheckedAt, Consumer<T> setter) {
		if (incoming != null) {
			setter.accept(incoming);
			packageCheckedAt.put(name, now);
		}
		else if (wasFetched) {
			setter.accept(null);
			packageCheckedAt.remove(name);
		}
	}

	/**
	 * Names of the packages that came back with data, in Twilio's snake_case. Empty when only basic data was returned.
	 * A package that Twilio returned with an {@code error_code} (for example an unsupported country) carries no data and
	 * is not billed, so it is not listed here. The package object itself is still stored, error code included.
	 */
	private static List<String> packages(PhoneResult result) {
		List<String> packages = new ArrayList<>();
		PhoneResult.LineTypeIntelligence lineType = result.getLineTypeIntelligence();
		if (lineType != null && noError(lineType.getErrorCode())) packages.add("line_type_intelligence");
		if (result.getLineStatus() != null && noError(result.getLineStatus().getErrorCode())) packages.add("line_status");
		if (result.getCallerName() != null && noError(result.getCallerName().getErrorCode())) packages.add("caller_name");
		if (result.getSimSwap() != null && noError(result.getSimSwap().getErrorCode())) packages.add("sim_swap");
		if (result.getCallForwarding() != null && noError(result.getCallForwarding().getErrorCode())) packages.add("call_forwarding");
		if (result.getReassignedNumber() != null && noError(result.getReassignedNumber().getErrorCode())) packages.add("reassigned_number");
		if (result.getSmsPumpingRisk() != null && noError(result.getSmsPumpingRisk().getErrorCode())) packages.add("sms_pumping_risk");
		if (result.getPhoneNumberQualityScore() != null) packages.add("phone_number_quality_score");
		return packages;
	}

	private static boolean noError(Object errorCode) {
		return errorCode == null || errorCode.toString().isBlank();
	}

	private static PhoneResult.LineTypeIntelligence lineType(ProviderPhoneResponse.LineTypeIntelligence p) {
		if (p == null) return null;
		PhoneResult.LineTypeIntelligence e = new PhoneResult.LineTypeIntelligence();
		e.setType(p.type());
		e.setCarrierName(p.carrierName());
		e.setMobileCountryCode(p.mobileCountryCode());
		e.setMobileNetworkCode(p.mobileNetworkCode());
		e.setErrorCode(p.errorCode());
		return e;
	}

	private static PhoneResult.LineStatus lineStatus(ProviderPhoneResponse.LineStatus p) {
		if (p == null) return null;
		PhoneResult.LineStatus e = new PhoneResult.LineStatus();
		e.setStatus(p.status());
		e.setErrorCode(p.errorCode());
		return e;
	}

	private static PhoneResult.CallerName callerName(ProviderPhoneResponse.CallerName p) {
		if (p == null) return null;
		PhoneResult.CallerName e = new PhoneResult.CallerName();
		e.setCallerName(p.callerName());
		e.setCallerType(p.callerType());
		e.setErrorCode(p.errorCode());
		return e;
	}

	private static PhoneResult.SimSwap simSwap(ProviderPhoneResponse.SimSwap p) {
		if (p == null) return null;
		PhoneResult.SimSwap e = new PhoneResult.SimSwap();
		if (p.lastSimSwap() != null) {
			PhoneResult.LastSimSwap last = new PhoneResult.LastSimSwap();
			last.setLastSimSwapDate(p.lastSimSwap().lastSimSwapDate());
			last.setSwappedPeriod(p.lastSimSwap().swappedPeriod());
			last.setSwappedInPeriod(p.lastSimSwap().swappedInPeriod());
			e.setLastSimSwap(last);
		}
		e.setCarrierName(p.carrierName());
		e.setMobileCountryCode(p.mobileCountryCode());
		e.setMobileNetworkCode(p.mobileNetworkCode());
		e.setErrorCode(p.errorCode());
		return e;
	}

	private static PhoneResult.CallForwarding callForwarding(ProviderPhoneResponse.CallForwarding p) {
		if (p == null) return null;
		PhoneResult.CallForwarding e = new PhoneResult.CallForwarding();
		e.setCallForwardingEnabled(p.callForwardingEnabled());
		e.setErrorCode(p.errorCode());
		return e;
	}

	private static PhoneResult.ReassignedNumber reassignedNumber(ProviderPhoneResponse.ReassignedNumber p) {
		if (p == null) return null;
		PhoneResult.ReassignedNumber e = new PhoneResult.ReassignedNumber();
		e.setLastVerifiedDate(p.lastVerifiedDate());
		e.setIsNumberReassigned(p.isNumberReassigned());
		e.setErrorCode(p.errorCode());
		return e;
	}

	private static PhoneResult.SmsPumpingRisk smsPumpingRisk(ProviderPhoneResponse.SmsPumpingRisk p) {
		if (p == null) return null;
		PhoneResult.SmsPumpingRisk e = new PhoneResult.SmsPumpingRisk();
		e.setCarrierRiskCategory(p.carrierRiskCategory());
		e.setNumberBlocked(p.numberBlocked());
		e.setNumberBlockedDate(p.numberBlockedDate());
		e.setNumberBlockedLast3Months(p.numberBlockedLast3Months());
		e.setSmsPumpingRiskScore(p.smsPumpingRiskScore());
		e.setErrorCode(p.errorCode());
		return e;
	}
}
