package com.todayit.place.raw.service;

import com.todayit.place.raw.service.model.PlaceNormalizationResult;
import com.todayit.place.raw.service.model.PlaceNormalizationResult.Reason;
import com.todayit.place.raw.service.model.PlaceNormalizationResult.Status;
import com.todayit.place.raw.service.model.RawPlaceSnapshot;
import com.todayit.place.raw.service.model.RegionCodes;
import com.todayit.place.raw.support.PlaceDescriptionText;
import com.todayit.place.service.model.NormalizedPlace;
import com.todayit.place.service.model.NormalizedPlace.Category;
import com.todayit.place.service.model.NormalizedPlace.Image;
import com.todayit.place.service.model.PlaceProvider;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 문화시설 상세와 목록의 좌표를 공통 장소 형식으로 변환한다. */
@Service
public class CulturePlaceNormalizationService implements PlaceNormalizer {

  private static final Map<String, Category> DETAIL_CATEGORIES =
      Map.of(
          "공연장",
          Category.PERFORMANCE,
          "미술관",
          Category.EXHIBITION_MUSEUM,
          "박물관",
          Category.EXHIBITION_MUSEUM);
  private static final Map<String, Category> LIST_CATEGORIES =
      Map.of(
          "performingplace",
          Category.PERFORMANCE,
          "artgallery",
          Category.EXHIBITION_MUSEUM,
          "museum",
          Category.EXHIBITION_MUSEUM);
  private final JsonMapper json = JsonMapper.builder().build();
  private final CulturePlaceRegionQueryService regions;

  /**
   * @param regions 지역 기준표를 사용한 주소 매칭
   */
  public CulturePlaceNormalizationService(CulturePlaceRegionQueryService regions) {
    this.regions = regions;
  }

  @Override
  public String provider() {
    return PlaceProvider.CULTURE.name();
  }

  @Override
  public PlaceNormalizationResult normalize(RawPlaceSnapshot raw) {
    if (!provider().equals(raw.provider())) {
      return result(raw, Status.EXCLUDED, Reason.UNSUPPORTED_PROVIDER, null);
    }
    if (!"SUCCESS".equals(raw.status())) {
      return result(raw, Status.EXCLUDED, Reason.NOT_COLLECTED, null);
    }
    JsonNode payload;
    try {
      payload = json.readTree(raw.payloadJson());
    } catch (JacksonException | IllegalArgumentException exception) {
      return review(raw, Reason.INVALID_PAYLOAD);
    }
    JsonNode lists = payload.path("lists");
    JsonNode detail = payload.path("detail");
    if (!matchesId(detail, raw.sourceId())
        || !lists.isObject()
        || lists.isEmpty()
        || lists.valueStream().anyMatch(row -> !matchesId(row, raw.sourceId()))) {
      return review(raw, Reason.INVALID_PAYLOAD);
    }
    String sourceType = firstText(detail, "culClName", "culGrpName");
    Category category = category(sourceType, lists);
    if (category == null) {
      return review(raw, Reason.CATEGORY_UNMAPPED);
    }
    String name = text(detail, "culName");
    if (!hasLength(name, 50)) {
      return review(raw, Reason.INVALID_NAME);
    }
    String address = text(detail, "culAddr");
    if (!hasLength(address, 255)) {
      return review(raw, Reason.INVALID_ADDRESS);
    }
    Optional<Coordinates> coordinates = coordinates(detail, lists);
    if (coordinates.isEmpty()) {
      return review(raw, Reason.INVALID_COORDINATES);
    }
    Optional<RegionCodes> region = regions.findRegionCodes(address);
    if (region.isEmpty()) {
      return result(raw, Status.REGION_NOT_FOUND, null, null);
    }
    Coordinates point = coordinates.orElseThrow();
    RegionCodes codes = region.orElseThrow();
    NormalizedPlace place =
        new NormalizedPlace(
            name,
            address,
            point.latitude(),
            point.longitude(),
            category,
            codes.sidoCode(),
            codes.sigunguCode(),
            sourceType,
            PlaceDescriptionText.fromHtml(text(detail, "culCont")),
            Map.of(),
            image(text(detail, "culViewImg1")));
    return result(raw, Status.NORMALIZED, null, place);
  }

  private Category category(String sourceType, JsonNode lists) {
    if (!sourceType.isEmpty()) {
      Category detailCategory = DETAIL_CATEGORIES.get(sourceType);
      if (detailCategory != null) {
        return detailCategory;
      }
      if (sourceType.contains("도서관") || sourceType.contains("회관")) {
        return null;
      }
    }
    List<Category> listed =
        lists.properties().stream()
            .map(entry -> LIST_CATEGORIES.get(entry.getKey()))
            .distinct()
            .toList();
    return listed.size() == 1 ? listed.getFirst() : null;
  }

  private Optional<Coordinates> coordinates(JsonNode detail, JsonNode lists) {
    String latitude = text(detail, "gpsY");
    String longitude = text(detail, "gpsX");
    if (!latitude.isEmpty() && !longitude.isEmpty()) {
      return coordinatePair(latitude, longitude);
    }
    List<Coordinates> points =
        lists
            .valueStream()
            .flatMap(row -> coordinatePair(text(row, "gpsY"), text(row, "gpsX")).stream())
            .distinct()
            .toList();
    return points.size() == 1 ? Optional.of(points.getFirst()) : Optional.empty();
  }

  private Optional<Coordinates> coordinatePair(String latitude, String longitude) {
    try {
      BigDecimal lat = new BigDecimal(latitude);
      BigDecimal lng = new BigDecimal(longitude);
      if (lat.compareTo(BigDecimal.valueOf(90)) > 0 || lng.compareTo(BigDecimal.valueOf(180)) > 0) {
        return Optional.empty();
      }
      lat = lat.setScale(8, RoundingMode.HALF_UP);
      lng = lng.setScale(8, RoundingMode.HALF_UP);
      if (lat.signum() > 0 && lng.signum() > 0) {
        return Optional.of(new Coordinates(lat, lng));
      }
    } catch (NumberFormatException | ArithmeticException exception) {
      return Optional.empty();
    }
    return Optional.empty();
  }

  private List<Image> image(String value) {
    try {
      URI uri = URI.create(value.replace(" ", "%20"));
      String url = uri.toASCIIString();
      if (("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
          && uri.getHost() != null
          && uri.getRawUserInfo() == null
          && url.length() <= 2048) {
        return List.of(new Image(url, null, null, null, null));
      }
    } catch (IllegalArgumentException exception) {
      // 표시 가능한 URL이 없더라도 시설은 적재한다.
    }
    return List.of();
  }

  private String firstText(JsonNode node, String primary, String fallback) {
    String value = text(node, primary);
    return value.isEmpty() ? text(node, fallback) : value;
  }

  private String text(JsonNode node, String field) {
    return node.path(field).asText("").strip();
  }

  private boolean matchesId(JsonNode node, String sourceId) {
    return node.isObject() && sourceId.equals(node.path("seq").asText());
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

  private record Coordinates(BigDecimal latitude, BigDecimal longitude) {}
}
