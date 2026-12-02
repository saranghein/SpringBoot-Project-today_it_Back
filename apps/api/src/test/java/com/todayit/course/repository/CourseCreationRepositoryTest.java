package com.todayit.course.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.todayit.course.entity.Course;
import com.todayit.course.entity.CoursePlace;
import com.todayit.course.entity.CourseStatus;
import com.todayit.course.entity.CourseTransport;
import com.todayit.course.entity.CourseVisibility;
import com.todayit.course.entity.RegionCourse;
import com.todayit.course.entity.Theme;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

@DataJpaTest(
    properties = {
      "spring.flyway.enabled=false",
      "spring.jpa.hibernate.ddl-auto=create-drop",
      "spring.jpa.properties.hibernate.auto_quote_keyword=true"
    })
@EntityScan({"com.todayit.course.entity", "com.todayit.region.entity"})
@Import(CourseCreationRepositoryTest.RepositoryConfiguration.class)
class CourseCreationRepositoryTest {
  @Test
  @DisplayName("내 코스 목록과 전체 건수에는 본인의 확정·공개 코스만 포함한다")
  void excludesOwnDraftsFromMyCoursesAndTotalCount() {
    // given
    LocalDateTime now = LocalDateTime.of(2026, 12, 2, 10, 0);
    for (CourseStatus status : CourseStatus.values()) {
      for (CourseVisibility visibility : CourseVisibility.values()) {
        Course course =
            Course.createDraft(
                "member-1",
                status.name() + visibility.name(),
                CourseTransport.CAR,
                now,
                now.plusHours(2),
                List.of(),
                now);
        ReflectionTestUtils.setField(course, "status", status);
        ReflectionTestUtils.setField(course, "visibility", visibility);
        courses.save(course);
      }
    }
    Course deleted =
        Course.createDraft(
            "member-1", "삭제된 확정 코스", CourseTransport.CAR, now, now.plusHours(2), List.of(), now);
    ReflectionTestUtils.setField(deleted, "status", CourseStatus.ACTIVE);
    ReflectionTestUtils.setField(deleted, "deletedAt", now);
    courses.save(deleted);
    Course other =
        Course.createDraft(
            "member-2", "다른 회원 코스", CourseTransport.CAR, now, now.plusHours(2), List.of(), now);
    ReflectionTestUtils.setField(other, "status", CourseStatus.ACTIVE);
    courses.saveAndFlush(other);
    entities.clear();
    PageRequest pageable = PageRequest.of(0, 1, Sort.by("courseId"));

    // when
    Page<Course> first = courses.findPublicActiveByMemberId("member-1", pageable);
    Page<Course> second = courses.findPublicActiveByMemberId("member-1", pageable.next());
    // then
    assertThat(first.getTotalElements()).isEqualTo(1);
    assertThat(first.getContent())
        .singleElement()
        .satisfies(
            course -> {
              assertThat(course.getStatus()).isEqualTo(CourseStatus.ACTIVE);
              assertThat(course.getVisibility()).isEqualTo(CourseVisibility.PUBLIC);
            });
    assertThat(second.getTotalElements()).isEqualTo(1);
    assertThat(second.getContent()).isEmpty();
  }

  @TestConfiguration(proxyBeanMethods = false)
  @EnableJpaRepositories(basePackageClasses = CourseRepository.class)
  static class RepositoryConfiguration {}

  @Autowired private CourseRepository courses;
  @Autowired private EntityManager entities;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("종료 시각으로 생성한 DRAFT와 지역·콘셉트 관계를 함께 저장한다")
  void persistsDraftWithEndTime() {
    // given
    LocalDateTime start = LocalDateTime.of(2026, 12, 1, 10, 0);
    LocalDateTime end = start.plusHours(4);
    jdbc.update("insert into theme (theme_id, name) values (3, '감성적'), (4, '여유로움')");
    List<Theme> themes = courses.findThemesByNames(List.of("감성적", "여유로움"));
    Course course =
        Course.createDraft(
            "member-1", "종로 데이트", CourseTransport.WALKING, start, end, themes, start.minusDays(1));
    course.getRegions().add(com.todayit.course.entity.RegionCourse.create(course, 7));
    course.getRegions().add(com.todayit.course.entity.RegionCourse.create(course, 8));

    // when
    int id = courses.saveAndFlush(course).getSnapshot().courseId();
    entities.clear();

    // then
    Map<String, Object> row = jdbc.queryForMap("select * from course where course_id = ?", id);
    assertThat(row.get("MEMBER_ID")).isEqualTo("member-1");
    assertThat(row.get("STATUS")).isEqualTo("DRAFT");
    assertThat(row.get("VISIBILITY")).isEqualTo("PRIVATE");
    assertThat(row.get("VIEW_COUNT")).isEqualTo(0);
    assertThat(row.get("COURSE_SUMMARY")).isNull();
    assertThat(courses.findById(id).orElseThrow().getSnapshot().endAt()).isEqualTo(end);
    assertThat(
            jdbc.queryForList(
                "select region_id from region_course where course_id = ?", Integer.class, id))
        .containsExactlyInAnyOrder(7, 8);
    assertThat(
            jdbc.queryForList(
                "select theme_id from course_theme where course_id = ?", Integer.class, id))
        .containsExactlyInAnyOrder(3, 4);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from course_place where course_id = ?", Integer.class, id))
        .isZero();
  }

  @Test
  @DisplayName("종료 시각 없이 생성한 DRAFT도 정상 저장된다")
  void persistsDraftWithoutEndTime() {
    // given
    LocalDateTime start = LocalDateTime.of(2026, 12, 1, 10, 0);
    jdbc.update("insert into theme (theme_id, name) values (3, '감성적'), (4, '여유로움')");
    List<Theme> themes = courses.findThemesByNames(List.of("감성적", "여유로움"));
    Course course =
        Course.createDraft(
            "member-1", "종로 데이트", CourseTransport.WALKING, start, null, themes, start.minusDays(1));
    course.getRegions().add(com.todayit.course.entity.RegionCourse.create(course, 7));
    course.getRegions().add(com.todayit.course.entity.RegionCourse.create(course, 8));

    // when
    int id = courses.saveAndFlush(course).getSnapshot().courseId();
    entities.clear();

    // then
    Map<String, Object> row = jdbc.queryForMap("select * from course where course_id = ?", id);
    assertThat(row.get("MEMBER_ID")).isEqualTo("member-1");
    assertThat(row.get("END_AT")).isNull();
    assertThat(courses.findById(id).orElseThrow().getSnapshot().endAt()).isNull();
  }

  @Test
  @DisplayName("코스 테마는 존재하지 않는 테마를 FK로 참조할 수 없다")
  void rejectsMissingThemeReference() {
    // given
    LocalDateTime start = LocalDateTime.of(2026, 12, 1, 10, 0);
    LocalDateTime end = start.plusHours(4);
    Course course =
        Course.createDraft(
            "member-1",
            "종로 데이트",
            CourseTransport.WALKING,
            start,
            end,
            List.of(entities.getReference(Theme.class, 999)),
            start);

    // when
    DataIntegrityViolationException exception =
        assertThrows(DataIntegrityViolationException.class, () -> courses.saveAndFlush(course));

    // then
    assertThat(exception.getCause()).isNotNull();
  }

  @Test
  @DisplayName("코스에 장소를 추가하고 저장하면 coursePlaceId가 정상 생성된다")
  void persistsCoursePlacesWithGeneratedId() {
    // given
    Course course =
        Course.createDraft(
            "member-1",
            "종로 데이트",
            CourseTransport.WALKING,
            LocalDateTime.now(),
            null,
            List.of(),
            LocalDateTime.now());
    course = courses.saveAndFlush(course);

    // when
    addPlace(course, 10, null, 60);
    Course savedCourse = courses.saveAndFlush(course);
    CoursePlace savedPlace =
        savedCourse.getCoursePlaces().stream()
            .filter(cp -> cp.getOrder() == 1)
            .findFirst()
            .orElseThrow();

    // then
    assertThat(savedPlace.getCoursePlaceId()).isPositive();
    assertThat(savedPlace.getPlaceId()).isEqualTo(10);
    assertThat(savedPlace.getOrder()).isEqualTo(1);
    assertThat(savedPlace.getStayMinute()).isEqualTo(60);
  }

  @Test
  @DisplayName("동일한 장소를 2회까지 추가하여 저장할 수 있다")
  void persistsDuplicatePlacesUpToTwice() {
    // given
    Course course =
        Course.createDraft(
            "member-1",
            "종로 데이트",
            CourseTransport.WALKING,
            LocalDateTime.now(),
            null,
            List.of(),
            LocalDateTime.now());
    course = courses.saveAndFlush(course);

    // when
    addPlace(course, 10, null, 60);
    addPlace(course, 10, null, 30);
    Course savedCourse = courses.saveAndFlush(course);

    // then
    List<CoursePlace> savedPlaces = savedCourse.getCoursePlaces();
    assertThat(savedPlaces).hasSize(2);
    assertThat(savedPlaces.get(0).getPlaceId()).isEqualTo(10);
    assertThat(savedPlaces.get(0).getOrder()).isEqualTo(1);
    assertThat(savedPlaces.get(0).getCoursePlaceId()).isPositive();
    assertThat(savedPlaces.get(1).getPlaceId()).isEqualTo(10);
    assertThat(savedPlaces.get(1).getOrder()).isEqualTo(2);
    assertThat(savedPlaces.get(1).getCoursePlaceId()).isPositive();
    assertThat(savedPlaces.get(0).getCoursePlaceId())
        .isNotEqualTo(savedPlaces.get(1).getCoursePlaceId());
  }

  @Test
  @DisplayName("코스 장소의 방문 순서를 변경하고 저장하면 DB 순서가 갱신된다")
  void reordersCoursePlacesAndPersists() {
    // given
    Course course =
        Course.createDraft(
            "member-1",
            "종로 데이트",
            CourseTransport.WALKING,
            LocalDateTime.now(),
            null,
            List.of(),
            LocalDateTime.now());
    addPlace(course, 10, null, 60);
    addPlace(course, 20, null, 30);
    addPlace(course, 30, null, 45);
    course = courses.saveAndFlush(course);

    int id1 = course.getCoursePlaces().get(0).getCoursePlaceId();
    int id2 = course.getCoursePlaces().get(1).getCoursePlaceId();
    int id3 = course.getCoursePlaces().get(2).getCoursePlaceId();

    // when: [id3, id1, id2] 순서로 변경
    course.getCoursePlaces().get(2).setOrder(-1);
    course.getCoursePlaces().get(0).setOrder(-2);
    course.getCoursePlaces().get(1).setOrder(-3);
    courses.flush();
    course.getCoursePlaces().get(2).setOrder(1);
    course.getCoursePlaces().get(0).setOrder(2);
    course.getCoursePlaces().get(1).setOrder(3);
    Course savedCourse = courses.saveAndFlush(course);

    // then
    Map<Integer, Integer> orderMap =
        savedCourse.getCoursePlaces().stream()
            .collect(
                java.util.stream.Collectors.toMap(
                    CoursePlace::getCoursePlaceId, CoursePlace::getOrder));
    assertThat(orderMap.get(id3)).isEqualTo(1);
    assertThat(orderMap.get(id1)).isEqualTo(2);
    assertThat(orderMap.get(id2)).isEqualTo(3);
  }

  private CoursePlace addPlace(
      Course course, int placeId, Integer targetOrder, Integer stayMinute) {
    int maxOrder =
        course.getCoursePlaces().stream().mapToInt(CoursePlace::getOrder).max().orElse(0);
    int assignedOrder =
        (targetOrder == null || targetOrder > maxOrder) ? maxOrder + 1 : Math.max(1, targetOrder);
    CoursePlace cp = CoursePlace.create(course, placeId, assignedOrder, stayMinute);
    course.getCoursePlaces().add(cp);
    return cp;
  }

  @Test
  @DisplayName("임시저장 코스의 생성 조건을 수정하면 변경 사항이 DB에 반영된다")
  void updatesConditionsSuccessfully() {
    // given
    Course course =
        Course.createDraft(
            "member-1",
            "내 코스",
            CourseTransport.CAR,
            LocalDateTime.of(2026, 12, 1, 10, 0),
            LocalDateTime.of(2026, 12, 1, 14, 0),
            List.of(),
            LocalDateTime.of(2026, 11, 24, 9, 0));
    course = courses.saveAndFlush(course);
    int courseId = course.getCourseId();

    LocalDateTime newStartAt = LocalDateTime.of(2026, 12, 2, 9, 0);
    LocalDateTime newEndAt = LocalDateTime.of(2026, 12, 2, 18, 0);
    LocalDateTime updatedAt = LocalDateTime.of(2026, 11, 24, 15, 0);

    // when
    int updatedCount =
        courses.updateConditions(
            courseId, newStartAt, newEndAt, CourseTransport.PUBLIC_TRANSPORT, updatedAt);
    entities.clear();

    // then
    assertThat(updatedCount).isEqualTo(1);
    Course updated = courses.findById(courseId).orElseThrow();
    assertThat(updated.getStartAt()).isEqualTo(newStartAt);
    assertThat(updated.getEndAt()).isEqualTo(newEndAt);
    assertThat(updated.getTransport()).isEqualTo(CourseTransport.PUBLIC_TRANSPORT);
    assertThat(updated.getUpdatedAt()).isEqualTo(updatedAt);
  }

  @Test
  @DisplayName("임시저장 코스의 이동수단을 변경하면 변경 사항이 DB에 반영된다")
  void updatesTransportSuccessfully() {
    // given
    Course course =
        Course.createDraft(
            "member-1",
            "내 코스",
            CourseTransport.CAR,
            LocalDateTime.of(2026, 12, 1, 10, 0),
            LocalDateTime.of(2026, 12, 1, 14, 0),
            List.of(),
            LocalDateTime.of(2026, 11, 24, 9, 0));
    course = courses.saveAndFlush(course);
    int courseId = course.getCourseId();

    LocalDateTime updatedAt = LocalDateTime.of(2026, 11, 24, 16, 0);

    // when
    int updatedCount = courses.updateTransport(courseId, CourseTransport.WALKING, updatedAt);
    entities.clear();

    // then
    assertThat(updatedCount).isEqualTo(1);
    Course updated = courses.findById(courseId).orElseThrow();
    assertThat(updated.getTransport()).isEqualTo(CourseTransport.WALKING);
    assertThat(updated.getUpdatedAt()).isEqualTo(updatedAt);
  }

  @Test
  @DisplayName("공개·확정·미삭제 코스를 지역, 콘셉트, 이동수단 조건 및 정렬에 맞게 페이지 조회한다")
  void findsPublicActiveCoursesWithFilters() {
    // given
    jdbc.update("insert into theme (theme_id, name) values (1, '로맨틱'), (2, '아늑함'), (3, '감성적')");
    List<Theme> romanticThemes = courses.findThemesByNames(List.of("로맨틱", "아늑함"));
    List<Theme> emotionalThemes = courses.findThemesByNames(List.of("감성적"));

    LocalDateTime now = LocalDateTime.of(2026, 11, 25, 10, 0);
    Course matchCourse =
        Course.createDraft(
            "member-1", "행궁동 로맨틱 코스", CourseTransport.WALKING, now, null, romanticThemes, now);
    ReflectionTestUtils.setField(matchCourse, "status", CourseStatus.ACTIVE);
    ReflectionTestUtils.setField(matchCourse, "visibility", CourseVisibility.PUBLIC);
    ReflectionTestUtils.setField(matchCourse, "viewCount", 50);
    matchCourse.getRegions().add(RegionCourse.create(matchCourse, 7));
    courses.saveAndFlush(matchCourse);

    Course privateCourse =
        Course.createDraft(
            "member-1", "비공개 코스", CourseTransport.WALKING, now, null, romanticThemes, now);
    ReflectionTestUtils.setField(privateCourse, "status", CourseStatus.ACTIVE);
    ReflectionTestUtils.setField(privateCourse, "visibility", CourseVisibility.PRIVATE);
    privateCourse.getRegions().add(RegionCourse.create(privateCourse, 7));
    courses.saveAndFlush(privateCourse);

    Course otherThemeCourse =
        Course.createDraft(
            "member-1", "다른 콘셉트 코스", CourseTransport.WALKING, now, null, emotionalThemes, now);
    ReflectionTestUtils.setField(otherThemeCourse, "status", CourseStatus.ACTIVE);
    ReflectionTestUtils.setField(otherThemeCourse, "visibility", CourseVisibility.PUBLIC);
    otherThemeCourse.getRegions().add(RegionCourse.create(otherThemeCourse, 7));
    courses.saveAndFlush(otherThemeCourse);
    entities.clear();

    // when
    Page<Course> page =
        courses.findPublicActiveCourses(
            List.of(7),
            true,
            List.of("로맨틱"),
            true,
            CourseTransport.WALKING,
            PageRequest.of(
                0, 20, Sort.by(Sort.Order.desc("viewCount"), Sort.Order.desc("courseId"))));

    // then
    assertThat(page.getTotalElements()).isEqualTo(1L);
    assertThat(page.getContent()).hasSize(1);
    assertThat(page.getContent().getFirst().getTitle()).isEqualTo("행궁동 로맨틱 코스");
  }

  @Test
  @DisplayName("시간 구간 검색은 분 경계와 초 단위 차이, 미입력 일정을 구분한다")
  void filtersByScheduledDurationBoundaries() {
    // given
    LocalDateTime start = LocalDateTime.of(2026, 12, 1, 23, 0);
    for (Long seconds : List.of(0L, 7200L, 7201L, 14400L, 14401L, -60L)) {
      Course course =
          Course.createDraft(
              "member-1",
              seconds.toString(),
              CourseTransport.CAR,
              start,
              start.plusSeconds(seconds),
              List.of(),
              start);
      ReflectionTestUtils.setField(course, "status", CourseStatus.ACTIVE);
      ReflectionTestUtils.setField(course, "visibility", CourseVisibility.PUBLIC);
      courses.save(course);
    }
    Course missing =
        Course.createDraft("member-1", "미입력", CourseTransport.CAR, start, null, List.of(), start);
    ReflectionTestUtils.setField(missing, "status", CourseStatus.ACTIVE);
    ReflectionTestUtils.setField(missing, "visibility", CourseVisibility.PUBLIC);
    courses.saveAndFlush(missing);
    PageRequest pageable = PageRequest.of(0, 1, Sort.by("courseId"));
    // when
    Page<Course> under =
        courses.findPublicActiveCoursesInDuration(
            List.of(-1), false, List.of(""), false, null, null, 120, pageable);
    Page<Course> middle =
        courses.findPublicActiveCoursesInDuration(
            List.of(-1), false, List.of(""), false, null, 120, 240, pageable);
    Page<Course> over =
        courses.findPublicActiveCoursesInDuration(
            List.of(-1), false, List.of(""), false, null, 240, null, pageable);
    // then
    assertThat(under.getTotalElements()).isEqualTo(1);
    assertThat(under.getContent()).extracting(Course::getTitle).containsExactly("7200");
    assertThat(middle.getTotalElements()).isEqualTo(2);
    assertThat(middle.getContent()).extracting(Course::getTitle).containsExactly("7201");
    assertThat(over.getTotalElements()).isEqualTo(1);
    assertThat(over.getContent()).extracting(Course::getTitle).containsExactly("14401");
  }
}
