package com.todayit.place.raw.service;

import com.todayit.place.raw.service.model.PlaceNormalizationResult;
import com.todayit.place.raw.service.model.PlaceNormalizationResult.Reason;
import com.todayit.place.raw.service.model.PlaceNormalizationResult.Status;
import com.todayit.place.raw.service.model.RawPlaceSnapshot;
import com.todayit.place.raw.support.PlaceDescriptionText;
import com.todayit.place.service.model.NormalizedPlace;
import com.todayit.place.service.model.NormalizedPlace.Category;
import com.todayit.place.service.model.NormalizedPlace.Image;
import com.todayit.place.service.model.NormalizedPlace.IntroductionField;
import com.todayit.place.service.model.PlaceProvider;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/** 레드테이블의 식당 원본을 저장 가능한 장소 형식으로 변환한다. */
@Service
public class RedtablePlaceNormalizationService implements PlaceNormalizer {

  private static final String SEOUL = "11";
  // 서울 자치구의 법정동 시군구 코드. 실제 기준 데이터 등록 여부는 적재 시 검사한다.
  private static final Map<String, String> DISTRICTS =
      Map.ofEntries(
          Map.entry("종로구", "110"),
          Map.entry("중구", "140"),
          Map.entry("용산구", "170"),
          Map.entry("성동구", "200"),
          Map.entry("광진구", "215"),
          Map.entry("동대문구", "230"),
          Map.entry("중랑구", "260"),
          Map.entry("성북구", "290"),
          Map.entry("강북구", "305"),
          Map.entry("도봉구", "320"),
          Map.entry("노원구", "350"),
          Map.entry("은평구", "380"),
          Map.entry("서대문구", "410"),
          Map.entry("마포구", "440"),
          Map.entry("양천구", "470"),
          Map.entry("강서구", "500"),
          Map.entry("구로구", "530"),
          Map.entry("금천구", "545"),
          Map.entry("영등포구", "560"),
          Map.entry("동작구", "590"),
          Map.entry("관악구", "620"),
          Map.entry("서초구", "650"),
          Map.entry("강남구", "680"),
          Map.entry("송파구", "710"),
          Map.entry("강동구", "740"));
  private static final Set<String> CAFE_TYPES = Set.of("커피숍", "다방", "제과점", "제과점영업");
  private static final Map<IntroductionField, String> OPERATING_FIELDS =
      Map.of(
          IntroductionField.OPENING_HOURS, "BSNS_TM_CN",
          IntroductionField.CLOSED_DAYS, "RESTDY_INFO_CN",
          IntroductionField.PARKING, "PRKG_POS_YN",
          IntroductionField.PET_ACCESS, "PET_ENTRN_POSBL_YN",
          IntroductionField.CHILDREN_PLAYROOM, "DCRN_YN",
          IntroductionField.RESTROOM, "TLROM_INFO_CN",
          IntroductionField.RESERVATION, "RSRV_MTHD_NM");

  private final JsonMapper json = JsonMapper.builder().build();
  private final URI imageBase;

  /**
   * @param imageBaseUrl 공급원이 확인한 이미지 디렉터리 URL. 빈 값이면 절대 URL만 반영한다.
   * @throws IllegalArgumentException 이미지 기준 URL이 유효한 HTTP(S) 디렉터리가 아닐 때
   */
  public RedtablePlaceNormalizationService(
      @Value("${todayit.place.redtable.image-base-url:}") String imageBaseUrl) {
    imageBase = imageBaseUrl.isBlank() ? null : URI.create(imageBaseUrl.strip());
    if (imageBase != null
        && (!isHttpUrl(imageBase)
            || !imageBase.getPath().endsWith("/")
            || imageBase.getQuery() != null
            || imageBase.getFragment() != null)) {
      throw new IllegalArgumentException("레드테이블 이미지 기준 URL은 /로 끝나는 HTTP(S) 디렉터리여야 합니다.");
    }
  }

  @Override
  public String provider() {
    return PlaceProvider.REDTABLE.name();
  }

  @Override
  public PlaceNormalizationResult normalize(RawPlaceSnapshot raw) {
    if (!provider().equals(raw.provider())) {
      return result(raw, Status.EXCLUDED, Reason.UNSUPPORTED_PROVIDER, null);
    }
    if (!"SUCCESS".equals(raw.status())) {
      return result(raw, Status.EXCLUDED, Reason.NOT_COLLECTED, null);
    }
    try {
      JsonNode payload = json.readTree(raw.payloadJson());
      JsonNode basic = payload.path("basic");
      JsonNode operations = payload.path("operations");
      JsonNode images = payload.path("images");
      if (!matchesId(basic, raw.sourceId())
          || (!operations.isNull() && !matchesId(operations, raw.sourceId()))
          || !(images instanceof ArrayNode imageRows)
          || imageRows.valueStream().anyMatch(row -> !matchesId(row, raw.sourceId()))) {
        return review(raw, Reason.INVALID_PAYLOAD);
      }
      return normalizePlace(raw, basic, operations, imageRows);
    } catch (JacksonException | IllegalArgumentException exception) {
      return review(raw, Reason.INVALID_PAYLOAD);
    }
  }

  private PlaceNormalizationResult normalizePlace(
      RawPlaceSnapshot raw, JsonNode basic, JsonNode operations, ArrayNode imageRows) {
    String name = text(basic, "RSTR_NM");
    if (!hasLength(name, 50)) {
      return review(raw, Reason.INVALID_NAME);
    }
    String address = text(basic, "RSTR_RDNMADR");
    if (address.isEmpty()) {
      address = text(basic, "RSTR_LNNO_ADRES");
    }
    if (!hasLength(address, 255)) {
      return review(raw, Reason.INVALID_ADDRESS);
    }
    String[] addressParts = address.split("\\s+", 3);
    String district =
        addressParts.length == 3 && Set.of("서울", "서울특별시").contains(addressParts[0])
            ? DISTRICTS.get(addressParts[1])
            : null;
    if (district == null) {
      return review(raw, Reason.INVALID_REGION_CODES);
    }
    BigDecimal latitude = coordinate(text(basic, "RSTR_LA"), 90);
    BigDecimal longitude = coordinate(text(basic, "RSTR_LO"), 180);
    if (latitude == null || longitude == null) {
      return review(raw, Reason.INVALID_COORDINATES);
    }
    String businessType = text(basic, "BSNS_STATM_BZCND_NM");
    String license = text(basic, "BSNS_LCNC_NM");
    Category category = category(businessType, license);
    if (category == null) {
      return review(raw, Reason.CATEGORY_UNMAPPED);
    }
    List<Image> images =
        imageRows
            .valueStream()
            .map(row -> imageUrl(text(row, "RSTR_IMG_URL")))
            .filter(Objects::nonNull)
            .distinct()
            .map(url -> new Image(url, null, null, null, null))
            .toList();
    NormalizedPlace place =
        new NormalizedPlace(
            name,
            address,
            latitude,
            longitude,
            category,
            SEOUL,
            district,
            businessType.isEmpty() ? license : businessType,
            PlaceDescriptionText.fromHtml(text(basic, "RSTR_INTRCN_CONT")),
            introduction(operations),
            images);
    return result(raw, Status.NORMALIZED, null, place);
  }

  private Category category(String businessType, String license) {
    if (CAFE_TYPES.contains(businessType) || CAFE_TYPES.contains(license)) {
      return Category.CAFE_DESSERT;
    }
    return "일반음식점".equals(license) ? Category.RESTAURANT : null;
  }

  private Map<IntroductionField, String> introduction(JsonNode operations) {
    Map<IntroductionField, String> fields = new EnumMap<>(IntroductionField.class);
    OPERATING_FIELDS.forEach(
        (field, key) -> {
          String value = text(operations, key);
          if (!value.isEmpty()) {
            fields.put(field, value);
          }
        });
    return fields;
  }

  private String imageUrl(String value) {
    if (value.isEmpty()) {
      return null;
    }
    try {
      URI uri = URI.create(value.replace(" ", "%20"));
      if (!uri.isAbsolute()) {
        if (imageBase == null || uri.getRawAuthority() != null) {
          return null;
        }
        uri = imageBase.resolve(uri).normalize();
        if (!uri.getPath().startsWith(imageBase.getPath())) {
          return null;
        }
      }
      String url = uri.toASCIIString();
      return isHttpUrl(uri) && url.length() <= 2048 ? url : null;
    } catch (IllegalArgumentException exception) {
      return null;
    }
  }

  private boolean isHttpUrl(URI uri) {
    return ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
        && uri.getHost() != null
        && uri.getRawUserInfo() == null;
  }

  private BigDecimal coordinate(String value, int maximum) {
    try {
      BigDecimal parsed = new BigDecimal(value);
      if (parsed.signum() <= 0 || parsed.compareTo(BigDecimal.valueOf(maximum)) > 0) {
        return null;
      }
      BigDecimal rounded = parsed.setScale(8, RoundingMode.HALF_UP);
      return rounded.signum() == 0 ? null : rounded;
    } catch (NumberFormatException | ArithmeticException exception) {
      return null;
    }
  }

  private boolean matchesId(JsonNode row, String sourceId) {
    return row.isObject() && sourceId.equals(row.path("RSTR_ID").asText());
  }

  private String text(JsonNode row, String field) {
    return row.path(field).asText("").strip();
  }

  private boolean hasLength(String value, int maximum) {
    return !value.isEmpty() && value.codePointCount(0, value.length()) <= maximum;
  }

  private PlaceNormalizationResult review(RawPlaceSnapshot raw, Reason reason) {
    return result(raw, Status.REVIEW_REQUIRED, reason, null);
  }

  private PlaceNormalizationResult result(
      RawPlaceSnapshot raw, Status status, Reason reason, NormalizedPlace place) {
    return new PlaceNormalizationResult(
        raw.rawId(), raw.provider(), raw.sourceId(), status, reason, place);
  }
}
