package com.todayit.place.client.external;

import com.todayit.place.client.external.PlaceSourceProperties.ProviderProperties;
import com.todayit.place.client.external.PlaceSourceProperties.TourApiProperties;
import com.todayit.place.client.external.culture.CulturePlaceDataSource;
import com.todayit.place.client.external.redtable.RedtablePlaceDataSource;
import com.todayit.place.client.external.support.PlaceSourceHttpClient;
import com.todayit.place.client.external.tourapi.TourApiPlaceDataSource;
import com.todayit.place.client.external.tourapi.TourApiRequestBudget;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;

/** 명시적으로 활성화한 원천만 등록합니다. 등록 또는 앱 시작 시 HTTP 호출은 하지 않습니다. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PlaceSourceProperties.class)
public class PlaceSourceConfiguration {

  /**
   * TourAPI 원천을 등록합니다.
   *
   * @param properties 공급원별 인증·호출 설정
   * @param budget 배포 환경이 제공하는 TourAPI 요청 예산
   * @return TourAPI 구현체
   */
  @Bean
  @ConditionalOnProperty(name = "todayit.place.sources.tourapi.enabled", havingValue = "true")
  public TourApiPlaceDataSource tourApiPlaceDataSource(
      PlaceSourceProperties properties, ObjectProvider<TourApiRequestBudget> budget) {
    TourApiProperties tourapi = properties.tourapi();
    return new TourApiPlaceDataSource(
        http(
            "https://apis.data.go.kr/B551011/KorService2",
            tourapi.serviceKey(),
            tourapi.timeout(),
            budget.getIfAvailable(() -> () -> {})::reserve),
        tourapi.mobileApp());
  }

  /**
   * 서울 레드테이블 원천을 등록합니다.
   *
   * @param properties 공급원별 인증·호출 설정
   * @return 서울 상품 구현체
   */
  @Bean
  @ConditionalOnProperty(name = "todayit.place.sources.redtable.enabled", havingValue = "true")
  public RedtablePlaceDataSource redtablePlaceDataSource(PlaceSourceProperties properties) {
    ProviderProperties redtable = properties.redtable();
    return new RedtablePlaceDataSource(
        http("https://seoul.openapi.redtable.global", redtable.serviceKey(), redtable.timeout()));
  }

  /**
   * 문화시설 원천을 등록합니다.
   *
   * @param properties 공급원별 인증·호출 설정
   * @return 문화시설 구현체
   */
  @Bean
  @ConditionalOnProperty(name = "todayit.place.sources.culture.enabled", havingValue = "true")
  public CulturePlaceDataSource culturePlaceDataSource(PlaceSourceProperties properties) {
    ProviderProperties culture = properties.culture();
    return new CulturePlaceDataSource(
        http(
            "https://apis.data.go.kr/B553457/nopenapi/rest/cultureartspaces",
            culture.serviceKey(),
            culture.timeout()));
  }

  /**
   * 구현체 목록으로 원천 Registry를 생성합니다.
   *
   * @param sources 활성화된 원천 목록
   * @return 식별자별 Registry
   */
  @Bean
  public PlaceDataSourceRegistry placeDataSourceRegistry(List<PlaceDataSource> sources) {
    return new PlaceDataSourceRegistry(sources);
  }

  /**
   * 응답을 최대 2MiB로 제한하는 Client를 생성합니다. 인증키는 인코딩 전 값으로 전달합니다.
   *
   * @param baseUrl 고정된 공식 공급원 주소
   * @param key 인코딩 전 발급키
   * @param timeout 바인딩된 전체 응답 제한 시간
   * @return 자동 재시도 없이 한 번 요청하는 공급원 HTTP Client
   * @throws IllegalArgumentException 제한 시간이 양수가 아닐 때
   */
  private PlaceSourceHttpClient http(String baseUrl, String key, Duration timeout) {
    return new PlaceSourceHttpClient(httpBuilder().build(), baseUrl, key, timeout);
  }

  /**
   * 요청 예산 예약 한 건이 HTTP 요청 시도 한 건에 대응하도록 전송 계층 자동 재시도를 끈다.
   *
   * @param baseUrl 고정된 공급원 API 주소
   * @param key URL 인코딩 전 발급키
   * @param timeout 공급원 응답을 기다릴 최대 시간
   * @param reserveRequest 전송 전에 실행할 요청 예산 예약 함수
   * @return 요청 예산을 적용하는 공급원 HTTP 클라이언트
   * @throws IllegalArgumentException 제한 시간이 양수가 아닐 때
   */
  private PlaceSourceHttpClient http(
      String baseUrl, String key, Duration timeout, Runnable reserveRequest) {
    WebClient client =
        httpBuilder()
            .clientConnector(new ReactorClientHttpConnector(HttpClient.create().disableRetry(true)))
            .build();
    return new PlaceSourceHttpClient(client, baseUrl, key, timeout, reserveRequest);
  }

  /**
   * 외부 응답을 디코딩할 때 사용할 메모리를 응답당 2 MiB로 제한한다.
   *
   * @return 공통 응답 크기 제한이 적용된 HTTP 클라이언트 빌더
   */
  private WebClient.Builder httpBuilder() {
    return WebClient.builder()
        .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(2 * 1024 * 1024));
  }
}
