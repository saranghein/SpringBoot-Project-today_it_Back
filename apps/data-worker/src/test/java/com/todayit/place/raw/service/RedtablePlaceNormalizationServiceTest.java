package com.todayit.place.raw.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.todayit.place.raw.service.model.PlaceNormalizationResult;
import com.todayit.place.raw.service.model.PlaceNormalizationResult.Reason;
import com.todayit.place.raw.service.model.PlaceNormalizationResult.Status;
import com.todayit.place.raw.service.model.RawPlaceSnapshot;
import com.todayit.place.service.model.NormalizedPlace.Category;
import com.todayit.place.service.model.NormalizedPlace.Image;
import com.todayit.place.service.model.NormalizedPlace.IntroductionField;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RedtablePlaceNormalizationServiceTest {

  private static final String PAYLOAD =
      """
      {
        "basic": {
          "RSTR_ID": "0007", "RSTR_NM": "표본 식당",
          "RSTR_LNNO_ADRES": "서울특별시 종로구 예시동 1",
          "RSTR_LA": "37.570000019", "RSTR_LO": 126.98,
          "BSNS_STATM_BZCND_NM": "커피숍", "BSNS_LCNC_NM": "휴게음식점",
          "RSTR_INTRCN_CONT": "<p>식당 소개</p>"
        },
        "operations": {"RSTR_ID": "0007", "BSNS_TM_CN": "11:00~15:00"},
        "images": [
          {"RSTR_ID": "0007", "RSTR_IMG_URL": "2021/restaurant/a.jpg"},
          {"RSTR_ID": "0007", "RSTR_IMG_URL": "https://example.test/photos/2021/restaurant/a.jpg"}
        ]
      }
      """;

  @Test
  @DisplayName("서울 식당의 지번주소와 운영정보를 매핑하고 동일한 이미지 URL을 한 번만 반영한다")
  void mapsDocumentedFieldsAndDeduplicatesImages() {
    // given
    RedtablePlaceNormalizationService service =
        new RedtablePlaceNormalizationService("https://example.test/photos/");

    // when
    PlaceNormalizationResult result = service.normalize(snapshot(PAYLOAD));

    // then
    assertThat(result.status()).isEqualTo(Status.NORMALIZED);
    assertThat(result.provider()).isEqualTo("REDTABLE");
    assertThat(result.sourceId()).isEqualTo("0007");
    assertThat(result.place().category()).isEqualTo(Category.CAFE_DESSERT);
    assertThat(result.place().sigunguCode()).isEqualTo("110");
    assertThat(result.place().address()).isEqualTo("서울특별시 종로구 예시동 1");
    assertThat(result.place().latitude()).isEqualByComparingTo("37.57000002");
    assertThat(result.place().description()).isEqualTo("식당 소개");
    assertThat(result.place().introduction())
        .containsEntry(IntroductionField.OPENING_HOURS, "11:00~15:00");
    assertThat(result.place().images())
        .extracting(Image::url)
        .containsExactly("https://example.test/photos/2021/restaurant/a.jpg");
  }

  @Test
  @DisplayName("결합한 원본의 운영정보 식당 ID가 다르면 검수 대상으로 분류한다")
  void rejectsAnOperationsRowFromAnotherRestaurant() {
    // given
    RedtablePlaceNormalizationService service = new RedtablePlaceNormalizationService("");
    String payload =
        PAYLOAD.replace(
            "\"RSTR_ID\": \"0007\", \"BSNS_TM_CN\"", "\"RSTR_ID\": \"8\", \"BSNS_TM_CN\"");

    // when
    PlaceNormalizationResult result = service.normalize(snapshot(payload));

    // then
    assertThat(result.reason()).isEqualTo(Reason.INVALID_PAYLOAD);
  }

  @Test
  @DisplayName("이미지 기준 URL이 없으면 절대 URL만 적재 대상으로 남긴다")
  void keepsOnlyAbsoluteImagesWithoutAnImageBase() {
    // given
    RedtablePlaceNormalizationService service = new RedtablePlaceNormalizationService("");
    String payload =
        PAYLOAD.replace(
            "https://example.test/photos/2021/restaurant/a.jpg", "https://example.test/b.jpg");

    // when
    PlaceNormalizationResult result = service.normalize(snapshot(payload));

    // then
    assertThat(result.place().images())
        .extracting(Image::url)
        .containsExactly("https://example.test/b.jpg");
  }

  private RawPlaceSnapshot snapshot(String payload) {
    return new RawPlaceSnapshot(1, "REDTABLE", "0007", "SUCCESS", payload);
  }
}
