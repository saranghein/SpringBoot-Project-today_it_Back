package com.todayit.member.entity;

import com.todayit.region.entity.Region;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** 로그인에 필요한 회원 정보를 나타낸다. */
@Entity
@Table(name = "member")
public class Member {
  @Id
  @Column(name = "member_id", length = 36)
  private String id;

  // LOCAL 회원만 이메일 저장, 소셜 회원은 null
  @Column(name = "email", length = 100)
  private String email;

  @Column(name = "password", length = 100)
  private String password;

  @Column(name = "nickname", nullable = false, length = 50)
  private String nickname;

  @Column(name = "nickname_updated_at")
  private LocalDateTime nicknameUpdatedAt;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "preferred_region")
  private Region preferredRegion;

  // 기존 코스 테마와 동일한 이름을 PostgreSQL 문자열 배열로 저장
  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(name = "preferred_theme", columnDefinition = "varchar(20)[]")
  private String[] preferredThemeNames;

  @Enumerated(EnumType.STRING)
  @Column(name = "provider", nullable = false, length = 20)
  private MemberProvider provider;

  // Google·Kakao에서 발급한 사용자 고유 식별자
  @Column(name = "provider_user_id", length = 255)
  private String providerUserId;

  @Column(name = "is_active", nullable = false)
  private boolean active;

  @Column(name = "created_at", nullable = false, updatable = false)
  private LocalDateTime createdAt;

  @Column(name = "profile_image", nullable = false, length = 2048)
  private String profileImage = DEFAULT_PROFILE_IMAGE;

  @Column(name = "updated_at")
  private LocalDateTime updatedAt;

  // 실제 회원 탈퇴가 완료된 시각이며, 단순 비활성 상태와 구분한다.
  @Column(name = "withdrawn_at")
  private LocalDateTime withdrawnAt;

  protected Member() {}

  private Member(
      String id,
      String email,
      String password,
      MemberProvider provider,
      String nickname,
      boolean active,
      LocalDateTime createdAt,
      String providerUserId) {

    this.id = id;
    // LOCAL 회원만 이메일을 저장
    // Google·Kakao 회원은 고유 ID로 식별
    this.email = provider == MemberProvider.LOCAL ? email : null;
    this.password = password;
    this.provider = provider;
    this.nickname = nickname;
    this.active = active;
    this.createdAt = createdAt;

    // Google 등 소셜 서비스에서 발급한 사용자 고유 식별자
    this.providerUserId = providerUserId;
  }

  // 모든 회원이 공통으로 사용하는 기본 프로필 이미지
  private static final String DEFAULT_PROFILE_IMAGE =
      "https://res.cloudinary.com/xmb52jrp/image/upload/v1793191339/default_profile.png";

  /**
   * 이메일과 비밀번호를 사용하는 로컬 회원을 생성한다.
   *
   * @param email 회원 이메일
   * @param encodedPassword 암호화된 비밀번호
   * @param nickname 회원 닉네임
   * @return 생성된 로컬 회원
   */
  public static Member createLocal(String email, String encodedPassword, String nickname) {
    return new Member(
        UUID.randomUUID().toString(),
        email,
        encodedPassword,
        MemberProvider.LOCAL,
        nickname,
        true,
        LocalDateTime.now(),
        null);
  }

  /**
   * Google 인증을 완료한 사용자의 회원 정보를 생성한다.
   *
   * <p>Google 회원은 자체 비밀번호를 저장하지 않고, Google 계정 고유 ID를 provider_user_id에 저장한다.
   *
   * @param providerUserId Google 계정 고유 식별자(sub)
   * @param nickname 사용자가 등록한 닉네임
   * @return 생성된 Google 회원
   */
  public static Member createGoogle(String providerUserId, String nickname) {

    return new Member(
        UUID.randomUUID().toString(),
        null,
        null,
        MemberProvider.GOOGLE,
        nickname,
        true,
        LocalDateTime.now(),
        providerUserId);
  }

  /**
   * Kakao 인증을 완료한 사용자의 회원 정보를 생성한다.
   *
   * <p>Kakao 회원은 자체 비밀번호를 저장하지 않으며, 이메일이 없어도 Kakao 계정 고유 ID로 식별한다.
   *
   * @param providerUserId Kakao 계정 고유 식별자
   * @param nickname 사용자가 등록한 닉네임
   * @return 생성된 Kakao 회원
   */
  public static Member createKakao(String providerUserId, String nickname) {

    return new Member(
        UUID.randomUUID().toString(),
        null,
        null,
        MemberProvider.KAKAO,
        nickname,
        true,
        LocalDateTime.now(),
        providerUserId);
  }

  public String getId() {
    return id;
  }

  public String getPassword() {
    return password;
  }

  public String getEmail() {
    return email;
  }

  public String getNickname() {
    return nickname;
  }

  public LocalDateTime getNicknameUpdatedAt() {
    return nicknameUpdatedAt;
  }

  public MemberProvider getProvider() {
    return provider;
  }

  public String getProviderUserId() {
    return providerUserId;
  }

  public LocalDateTime getCreatedAt() {
    return createdAt;
  }

  public boolean isActive() {
    return active;
  }

  public String getProfileImage() {
    return profileImage;
  }

  public LocalDateTime getUpdatedAt() {
    return updatedAt;
  }

  public LocalDateTime getWithdrawnAt() {
    return withdrawnAt;
  }

  public Region getPreferredRegion() {
    return preferredRegion;
  }

  /**
   * 회원이 선택한 선호 테마 이름 목록을 반환한다.
   *
   * @return 선호 테마 이름 목록, 설정하지 않았으면 빈 목록
   */
  public List<String> getPreferredThemes() {
    if (preferredThemeNames == null) {
      return List.of();
    }

    return List.copyOf(Arrays.asList(preferredThemeNames));
  }

  /**
   * 회원이 등록한 프로필 이미지 URL을 반환한다.
   *
   * @return 등록한 이미지 URL, 기본 이미지 상태라면 null
   */
  public String getRegisteredProfileImage() {
    return DEFAULT_PROFILE_IMAGE.equals(profileImage) ? null : profileImage;
  }
}
