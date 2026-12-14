package com.todayit.member.repository;

import com.todayit.member.entity.Member;
import com.todayit.member.entity.MemberProvider;
import com.todayit.region.entity.Region;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 회원 정보를 조회하고 저장하는 JPA Repository이다. */
public interface MemberRepository extends JpaRepository<Member, String> {

  /**
   * 이메일과 가입 방식으로 회원을 조회한다.
   *
   * @param email 조회할 이메일
   * @param provider 가입 방식
   * @return 해당 이메일의 회원, 없으면 empty
   */
  Optional<Member> findByEmailAndProvider(String email, MemberProvider provider);

  /**
   * 이메일과 가입 방식에 해당하는 회원이 존재하는지 확인한다.
   *
   * @param email 확인할 이메일
   * @param provider 가입 방식
   * @return 회원이 존재하면 true
   */
  boolean existsByEmailAndProvider(String email, MemberProvider provider);

  /**
   * 회원의 권한 목록을 조회한다.
   *
   * @param memberId 회원 식별자
   * @return 회원 권한 목록
   */
  @Query(
      value =
          """
                  SELECT r.name
                  FROM member_roles mr
                  JOIN roles r ON r.roles_id = mr.roles_id
                  WHERE mr.member_id = :memberId
                    AND r.deleted_at IS NULL
                  ORDER BY r.name
                  """,
      nativeQuery = true)
  List<String> findRoleNamesByMemberId(@Param("memberId") String memberId);

  /**
   * 로그인 제공자와 해당 제공자의 사용자 고유 식별자로 회원을 조회한다.
   *
   * @param provider 로그인 제공자
   * @param providerUserId 제공자가 발급한 사용자 고유 식별자
   * @return 일치하는 회원, 없으면 empty
   */
  Optional<Member> findByProviderAndProviderUserId(MemberProvider provider, String providerUserId);

  /**
   * 영문 대소문자와 앞뒤 공백을 제외하고 동일한 닉네임이 존재하는지 확인한다.
   *
   * @param nickname 확인할 닉네임
   * @return 동일한 닉네임이 존재하면 true
   */
  @Query(
      value =
          """
                  SELECT EXISTS (
                      SELECT 1
                      FROM member
                      WHERE LOWER(BTRIM(nickname)) = LOWER(BTRIM(:nickname))
                  )
                  """,
      nativeQuery = true)
  boolean existsByNormalizedNickname(@Param("nickname") String nickname);

  /**
   * 회원정보 변경을 위해 해당 회원 행을 잠그고 조회한다.
   *
   * @param memberId 회원 식별자
   * @return 회원 정보, 없으면 empty
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT m FROM Member m WHERE m.id = :memberId")
  Optional<Member> findByIdForUpdate(@Param("memberId") String memberId);

  /**
   * 활성 회원의 가입 방식을 조회한다.
   *
   * <p>탈퇴 인증 방식을 결정할 때 회원 엔티티 전체를 적재하지 않고 가입 방식만 확인한다.
   *
   * @param memberId 회원 식별자
   * @return 활성 회원의 가입 방식, 존재하지 않거나 비활성 상태이면 empty
   */
  @Query(
      """
          SELECT m.provider
          FROM Member m
          WHERE m.id = :memberId
            AND m.active = true
          """)
  Optional<MemberProvider> findActiveProviderById(@Param("memberId") String memberId);

  /**
   * 활성 회원의 프로필 이미지 URL과 수정 시각을 변경한다.
   *
   * @param memberId 회원 식별자
   * @param profileImage 이미지 URL
   * @param updatedAt 수정 시각
   * @return 변경된 행 수
   */
  @Modifying(flushAutomatically = true)
  @Query(
      """
    UPDATE Member m
    SET m.profileImage = :profileImage,
        m.updatedAt = :updatedAt
    WHERE m.id = :memberId
      AND m.active = true
    """)
  int updateProfileImage(
      @Param("memberId") String memberId,
      @Param("profileImage") String profileImage,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 활성 회원의 프로필 이미지를 DB 기본값으로 복원한다.
   *
   * @param memberId 회원 식별자
   * @param updatedAt 수정 시각
   * @return 변경된 행 수
   */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          """
        UPDATE member
        SET profile_image = DEFAULT,
            updated_at = :updatedAt
        WHERE member_id = :memberId
          AND is_active = TRUE
        """,
      nativeQuery = true)
  int resetProfileImage(
      @Param("memberId") String memberId, @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 닉네임과 마지막 변경 시각을 갱신한다.
   *
   * @param memberId 회원 식별자
   * @param nickname 변경할 닉네임
   * @param updatedAt 변경 시각
   * @return 변경된 행 수
   */
  @Modifying(flushAutomatically = true)
  @Query(
      """
    UPDATE Member m
    SET m.nickname = :nickname,
        m.nicknameUpdatedAt = :updatedAt,
        m.updatedAt = :updatedAt
    WHERE m.id = :memberId
    """)
  int updateNickname(
      @Param("memberId") String memberId,
      @Param("nickname") String nickname,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 선호 지역과 수정 시각을 변경한다.
   *
   * @param memberId 회원 식별자
   * @param region 선택한 지역, 해제 시 null
   * @param updatedAt 수정 시각
   * @return 변경된 행 수
   */
  @Modifying(flushAutomatically = true)
  @Query(
      """
    UPDATE Member m
    SET m.preferredRegion = :region,
        m.updatedAt = :updatedAt
    WHERE m.id = :memberId
    """)
  int updatePreferredRegion(
      @Param("memberId") String memberId,
      @Param("region") Region region,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 선호 테마 이름 배열과 수정 시각을 변경한다.
   *
   * @param memberId 회원 식별자
   * @param themeNames 쉼표로 구분한 테마 이름, 빈 문자열이면 전체 해제
   * @param updatedAt 수정 시각
   * @return 변경된 행 수
   */
  @Modifying(flushAutomatically = true)
  @Query(
      value =
          """
                  UPDATE member
                  SET preferred_theme =
                      CAST(string_to_array(:themeNames, ',') AS varchar(20)[]),
                      updated_at = :updatedAt
                  WHERE member_id = :memberId
                  """,
      nativeQuery = true)
  int updatePreferredThemes(
      @Param("memberId") String memberId,
      @Param("themeNames") String themeNames,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 활성 회원을 탈퇴 상태로 변경하고 로그인 및 프로필 개인정보를 파기한다.
   *
   * <p>코스와 반응 데이터의 참조 관계를 유지하기 위해 회원 행과 내부 회원 식별자는 보존한다. 프로필 이미지는 DB 기본값으로 복원하며 기존 닉네임은 고유한 내부
   * 대체값으로 변경한다.
   *
   * @param memberId 탈퇴할 회원 식별자
   * @param updatedAt 탈퇴 처리 시각
   * @return 변경된 회원 수
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      value =
          """
                  UPDATE member
                  SET is_active = FALSE,
                      email = NULL,
                      password = NULL,
                      provider_user_id = NULL,
                      nickname = CONCAT('withdrawn_', member_id),
                      nickname_updated_at = NULL,
                      preferred_region = NULL,
                      preferred_theme = NULL,
                      profile_image = DEFAULT,
                      withdrawn_at = :updatedAt,
                      updated_at = :updatedAt
                  WHERE member_id = :memberId
                    AND is_active = TRUE
                    AND withdrawn_at IS NULL
                  """,
      nativeQuery = true)
  int deactivate(@Param("memberId") String memberId, @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 로그인 세션 발급 전 회원 행을 잠그고 활성 상태를 조회한다.
   *
   * @param memberId 회원 식별자
   * @return 회원 활성 상태, 존재하지 않으면 empty
   */
  @Query(
      value =
          """
                  SELECT is_active
                  FROM member
                  WHERE member_id = :memberId
                  FOR UPDATE
                  """,
      nativeQuery = true)
  Optional<Boolean> findActiveStatusForUpdate(@Param("memberId") String memberId);

  /**
   * 해당 회원이 현재 활성 상태인지 확인한다.
   *
   * @param id 회원 식별자
   * @return 활성 회원이 존재하면 true
   */
  boolean existsByIdAndActiveTrue(String id);

  /**
   * 로그인 인증을 위해 이메일과 가입 방식으로 회원 행을 잠그고 조회한다.
   *
   * <p>회원 탈퇴 및 비밀번호 재설정과 동시에 처리되는 경우 인증 정보의 일관성을 유지한다.
   *
   * @param email 회원 이메일
   * @param provider 로그인 제공자
   * @return 잠금을 획득한 회원 정보
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      """
    SELECT m FROM Member m
    WHERE m.email = :email
      AND m.provider = :provider
    """)
  Optional<Member> findByEmailAndProviderForUpdate(
      @Param("email") String email, @Param("provider") MemberProvider provider);

  /**
   * 활성 LOCAL 회원의 비밀번호를 변경한다.
   *
   * @param memberId 회원 식별자
   * @param encodedPassword BCrypt로 암호화한 비밀번호
   * @param updatedAt 수정 시각
   * @return 변경된 행 수
   */
  @Modifying(flushAutomatically = true)
  @Query(
      """
    UPDATE Member m
    SET m.password = :encodedPassword,
        m.updatedAt = :updatedAt
    WHERE m.id = :memberId
      AND m.active = true
      AND m.provider = com.todayit.member.entity.MemberProvider.LOCAL
    """)
  int updatePassword(
      @Param("memberId") String memberId,
      @Param("encodedPassword") String encodedPassword,
      @Param("updatedAt") LocalDateTime updatedAt);

  /**
   * 실제 탈퇴가 완료된 회원인지 확인한다.
   *
   * @param id 회원 식별자
   * @return 탈퇴 완료 여부
   */
  boolean existsByIdAndWithdrawnAtIsNotNull(String id);

  /**
   * 프로필 파일 정보가 남아 있는 탈퇴 회원을 조회한다.
   *
   * @param afterId 직전에 조회한 마지막 회원 식별자
   * @return 프로필 파일 정리 대상 회원 식별자 목록
   */
  @Query(
      value =
          """
                  SELECT m.member_id
                  FROM member m
                  WHERE m.withdrawn_at IS NOT NULL
                    AND m.member_id > :afterId
                    AND EXISTS (
                        SELECT 1
                        FROM file f
                        WHERE f.related_type = 'MEMBER_PROFILE'
                          AND f.related_id = m.member_id
                    )
                  ORDER BY m.member_id
                  LIMIT 100
                  """,
      nativeQuery = true)
  List<String> findWithdrawnMemberIdsWithProfileFiles(@Param("afterId") String afterId);
}
