package com.todayit.member.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.todayit.common.exception.InvalidRequestException;
import com.todayit.course.service.CourseQueryService;
import com.todayit.member.entity.Member;
import com.todayit.region.entity.Region;
import com.todayit.region.repository.RegionRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 회원 선호 지역 코드와 테마 배열의 PostgreSQL 저장 및 조회를 검증한다. */
@Testcontainers
@ActiveProfiles("test")
@SpringBootTest
@Transactional
class MemberPreferenceRepositoryTest {
  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRESQL =
      new PostgreSQLContainer("postgres:17-alpine")
          .withDatabaseName("todayit")
          .withUsername("todayit_user")
          .withPassword("todayit1234")
          .withUrlParam("currentSchema", "todayit");

  @Autowired private MemberRepository memberRepository;
  @Autowired private RegionRepository regionRepository;
  @Autowired private EntityManager entityManager;
  @Autowired private CourseQueryService courseQueryService;

  @Test
  @DisplayName("회원 선호 지역 FK와 테마 배열을 저장하고 다시 조회한다")
  void persistsUpdatedPreferences() {
    // given
    entityManager
        .createNativeQuery(
            """
                    INSERT INTO region (
                        sido_code, sigungu_code, sido_name, sigungu_name
                    )
                    VALUES ('11', '110', '서울특별시', '종로구')
                    """)
        .executeUpdate();

    Member member =
        Member.createLocal("preference-update@example.com", "encoded-password", "선호수정검증");

    memberRepository.saveAndFlush(member);
    entityManager.clear();

    Integer regionId = regionRepository.findIdsByCodes("11", "110").getFirst();

    Region region = regionRepository.findById(regionId).orElseThrow();

    LocalDateTime now = LocalDateTime.now();
    // when
    memberRepository.updatePreferredRegion(member.getId(), region, now);

    memberRepository.updatePreferredThemes(member.getId(), "조용함,로맨틱", now);

    entityManager.clear();

    // then
    Member loaded = memberRepository.findById(member.getId()).orElseThrow();

    assertThat(loaded.getPreferredRegion()).isNotNull();
    assertThat(loaded.getPreferredRegion().getRegionId()).isEqualTo(regionId);
    assertThat(loaded.getPreferredRegion().getSidoCode()).isEqualTo("11");
    assertThat(loaded.getPreferredRegion().getSigunguCode()).isEqualTo("110");

    assertThat(loaded.getPreferredThemes()).containsExactly("조용함", "로맨틱");

    assertThat(loaded.getNickname()).isEqualTo("선호수정검증");

    // when
    memberRepository.updatePreferredRegion(member.getId(), null, now);
    memberRepository.updatePreferredThemes(member.getId(), "", now);

    entityManager.clear();

    // then
    Member cleared = memberRepository.findById(member.getId()).orElseThrow();

    assertThat(cleared.getPreferredRegion()).isNull();
    assertThat(cleared.getPreferredThemes()).isEmpty();
  }

  @Test
  @DisplayName("기존 코스에 등록된 테마는 선호 테마 검증에 사용할 수 있다")
  void validatesRegisteredCourseThemes() {
    // given
    List<String> themes =
        List.of("조용함", "로맨틱", "아늑함", "감성적", "활기참", "이색적", "여유로움", "고급스러움", "레트로", "자연친화적");

    // when & then
    assertThatCode(() -> courseQueryService.validateThemes(themes)).doesNotThrowAnyException();

    assertThatThrownBy(() -> courseQueryService.validateThemes(List.of("없는테마")))
        .isInstanceOf(InvalidRequestException.class)
        .hasMessage("지원하지 않는 코스 콘셉트입니다.");
  }
}
