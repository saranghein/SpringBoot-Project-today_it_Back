package com.todayit.member.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.todayit.common.auth.token.RefreshTokenService;
import com.todayit.common.exception.BusinessException;
import com.todayit.common.exception.InvalidRequestException;
import com.todayit.common.file.entity.FileRelatedType;
import com.todayit.common.file.exception.FileErrorCode;
import com.todayit.common.file.exception.FileException;
import com.todayit.common.file.exception.FileStorageException;
import com.todayit.common.file.service.FileManagementService;
import com.todayit.common.file.service.model.FileResult;
import com.todayit.member.entity.Member;
import com.todayit.member.exception.MemberErrorCode;
import com.todayit.member.service.command.LoginCommand;
import com.todayit.member.service.model.MemberLoginResult;
import com.todayit.member.service.model.MemberProfileResult;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

/** 프로필 이미지 업로드 흐름과 예외 처리를 테스트한다. */
@ExtendWith(MockitoExtension.class)
class MemberProfileFacadeTest {
  private static final String MEMBER_ID = "member-123";
  private static final String PROFILE_IMAGE_URL = "https://example.com/profile.png";

  @Mock private MemberProfileService memberProfileService;

  @Mock private FileManagementService fileManagementService;

  @Mock private RefreshTokenService refreshTokenService;

  @Mock private MemberLoginService memberLoginService;

  private MemberProfileFacade facade;

  @BeforeEach
  void setUp() {
    facade =
        new MemberProfileFacade(
            memberProfileService, fileManagementService, refreshTokenService, memberLoginService);
  }

  @Test
  @DisplayName("동의한 활성 회원은 프로필 이미지를 등록할 수 있다")
  void uploadsProfileImageForAgreedMember() {
    // given
    MockMultipartFile file = createFile();

    MemberProfileResult expected =
        new MemberProfileResult(MEMBER_ID, PROFILE_IMAGE_URL, LocalDateTime.now());

    when(fileManagementService.uploadWithReferenceUpdate(
            eq(FileRelatedType.MEMBER_PROFILE), eq(MEMBER_ID), eq(List.of(file)), any()))
        .thenAnswer(
            invocation -> {
              Consumer<List<String>> callback = invocation.getArgument(3);
              callback.accept(List.of(PROFILE_IMAGE_URL));
              return List.of();
            });

    when(memberProfileService.changeProfileImage(MEMBER_ID, PROFILE_IMAGE_URL))
        .thenReturn(expected);

    // when
    MemberProfileResult result = facade.uploadProfileImage(MEMBER_ID, file);

    // then
    assertThat(result).isEqualTo(expected);

    InOrder order = inOrder(memberProfileService, fileManagementService);

    order.verify(memberProfileService).validateActiveMember(MEMBER_ID);
    order.verify(memberProfileService).validateProfileImageConsent(MEMBER_ID);

    order
        .verify(fileManagementService)
        .uploadWithReferenceUpdate(
            eq(FileRelatedType.MEMBER_PROFILE), eq(MEMBER_ID), eq(List.of(file)), any());

    order.verify(memberProfileService).changeProfileImage(MEMBER_ID, PROFILE_IMAGE_URL);
  }

  @Test
  @DisplayName("약관에 동의하지 않은 회원은 파일을 업로드할 수 없다")
  void rejectsMemberWithoutConsent() {
    // given
    MockMultipartFile file = createFile();

    doThrow(new BusinessException(MemberErrorCode.PROFILE_IMAGE_CONSENT_REQUIRED))
        .when(memberProfileService)
        .validateProfileImageConsent(MEMBER_ID);

    // when & then
    assertThatThrownBy(() -> facade.uploadProfileImage(MEMBER_ID, file))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode())
                    .isEqualTo(MemberErrorCode.PROFILE_IMAGE_CONSENT_REQUIRED));

    verifyNoInteractions(fileManagementService);

    verify(memberProfileService, never()).changeProfileImage(anyString(), anyString());
  }

  @Test
  @DisplayName("비활성 회원은 프로필 이미지를 등록할 수 없다")
  void rejectsInactiveMember() {
    // given
    MockMultipartFile file = createFile();

    doThrow(new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND))
        .when(memberProfileService)
        .validateActiveMember(MEMBER_ID);

    // when & then
    assertThatThrownBy(() -> facade.uploadProfileImage(MEMBER_ID, file))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));

    verify(memberProfileService, never()).validateProfileImageConsent(MEMBER_ID);
    verifyNoInteractions(fileManagementService);
  }

  @Test
  @DisplayName("업로드 파일이 없으면 등록을 거부한다")
  void rejectsNullFile() {
    // given: 업로드 파일을 null로 전달한다.
    // when & then
    assertThatThrownBy(() -> facade.uploadProfileImage(MEMBER_ID, null))
        .isInstanceOf(InvalidRequestException.class)
        .hasMessage("프로필 이미지는 필수입니다.");

    verifyNoInteractions(memberProfileService, fileManagementService);
  }

  @Test
  @DisplayName("파일 업로드에 실패하면 회원 프로필을 변경하지 않는다")
  void doesNotUpdateMemberWhenUploadFails() {
    // given
    MockMultipartFile file = createFile();

    FileException failure = new FileException(FileErrorCode.STORAGE_FAILED);

    when(fileManagementService.uploadWithReferenceUpdate(
            eq(FileRelatedType.MEMBER_PROFILE), eq(MEMBER_ID), eq(List.of(file)), any()))
        .thenThrow(failure);

    // when & then
    assertThatThrownBy(() -> facade.uploadProfileImage(MEMBER_ID, file)).isSameAs(failure);

    verify(memberProfileService, never()).changeProfileImage(anyString(), anyString());
  }

  /** 테스트에서 사용할 이미지 파일을 생성한다. */
  private MockMultipartFile createFile() {
    return new MockMultipartFile("file", "profile.png", "image/png", new byte[] {1, 2, 3});
  }

  @Test
  @DisplayName("프로필 이미지를 초기화하고 기존 파일을 삭제한다")
  void deletesProfileImage() {
    // given
    FileResult file = createProfileFile();

    MemberProfileResult expected =
        new MemberProfileResult(MEMBER_ID, null, LocalDateTime.of(2026, 11, 10, 10, 0));

    when(fileManagementService.findAll(FileRelatedType.MEMBER_PROFILE, MEMBER_ID))
        .thenReturn(List.of(file));

    when(memberProfileService.resetProfileImage(MEMBER_ID)).thenReturn(expected);

    // when
    MemberProfileResult result = facade.deleteProfileImage(MEMBER_ID);

    // then
    assertThat(result).isEqualTo(expected);

    InOrder order = inOrder(memberProfileService, fileManagementService);

    order.verify(memberProfileService).validateActiveMember(MEMBER_ID);

    order.verify(fileManagementService).findAll(FileRelatedType.MEMBER_PROFILE, MEMBER_ID);

    order.verify(memberProfileService).resetProfileImage(MEMBER_ID);

    order
        .verify(fileManagementService)
        .delete(FileRelatedType.MEMBER_PROFILE, MEMBER_ID, List.of(1L));
  }

  @Test
  @DisplayName("기본 이미지 상태에서는 파일 삭제를 요청하지 않는다")
  void skipsFileDeletionWhenNoFileExists() {
    // given
    when(fileManagementService.findAll(FileRelatedType.MEMBER_PROFILE, MEMBER_ID))
        .thenReturn(List.of());

    when(memberProfileService.resetProfileImage(MEMBER_ID))
        .thenReturn(
            new MemberProfileResult(MEMBER_ID, null, LocalDateTime.of(2026, 11, 10, 10, 0)));

    // when
    MemberProfileResult result = facade.deleteProfileImage(MEMBER_ID);

    // then
    assertThat(result.profileImage()).isNull();

    verify(fileManagementService, never())
        .delete(eq(FileRelatedType.MEMBER_PROFILE), eq(MEMBER_ID), any());
  }

  @Test
  @DisplayName("외부 파일 삭제 실패 시 예외를 전달하고 재시도할 수 있도록 한다")
  void propagatesStorageDeletionFailure() {
    // given
    FileResult file = createProfileFile();

    MemberProfileResult expected =
        new MemberProfileResult(MEMBER_ID, null, LocalDateTime.of(2026, 11, 10, 10, 0));

    when(fileManagementService.findAll(FileRelatedType.MEMBER_PROFILE, MEMBER_ID))
        .thenReturn(List.of(file));

    when(memberProfileService.resetProfileImage(MEMBER_ID)).thenReturn(expected);

    FileStorageException failure = new FileStorageException();

    doThrow(failure)
        .when(fileManagementService)
        .delete(FileRelatedType.MEMBER_PROFILE, MEMBER_ID, List.of(1L));

    // when & then
    assertThatThrownBy(() -> facade.deleteProfileImage(MEMBER_ID)).isSameAs(failure);

    verify(memberProfileService).resetProfileImage(MEMBER_ID);

    verify(fileManagementService).delete(FileRelatedType.MEMBER_PROFILE, MEMBER_ID, List.of(1L));
  }

  private FileResult createProfileFile() {
    return new FileResult(
        1L,
        FileRelatedType.MEMBER_PROFILE,
        MEMBER_ID,
        "profile.png",
        "image/profile-old",
        "image/png",
        100L,
        LocalDateTime.of(2026, 11, 1, 10, 0));
  }

  @Test
  @DisplayName("프로필 초기화 실패 시 기존 파일을 삭제하지 않는다")
  void doesNotDeleteFileWhenProfileResetFails() {
    // given
    when(fileManagementService.findAll(FileRelatedType.MEMBER_PROFILE, MEMBER_ID))
        .thenReturn(List.of(createProfileFile()));

    BusinessException failure = new BusinessException(MemberErrorCode.MEMBER_NOT_FOUND);

    when(memberProfileService.resetProfileImage(MEMBER_ID)).thenThrow(failure);

    // when & then
    assertThatThrownBy(() -> facade.deleteProfileImage(MEMBER_ID)).isSameAs(failure);

    verify(fileManagementService, never())
        .delete(eq(FileRelatedType.MEMBER_PROFILE), eq(MEMBER_ID), any());
  }

  @Test
  @DisplayName("회원 탈퇴 시 개인정보와 모든 세션을 정리한다")
  void withdrawsMember() {
    // given: 기존 회원 식별자 MEMBER_ID를 사용한다.

    // when
    facade.withdraw(MEMBER_ID);

    // then
    verify(memberProfileService).withdraw(MEMBER_ID);
    verify(refreshTokenService).deleteAll(MEMBER_ID);
  }

  @Test
  @DisplayName("Redis 세션 삭제에 실패하면 회원 탈퇴 처리를 실패로 종료한다")
  void rejectsWithdrawalWhenSessionDeletionFails() {
    // given
    doThrow(new IllegalStateException("Redis 연결 실패"))
        .when(refreshTokenService)
        .deleteAll(MEMBER_ID);

    // when & then
    assertThatThrownBy(() -> facade.withdraw(MEMBER_ID)).isInstanceOf(IllegalStateException.class);

    // 회원 비활성화 호출 이후 Redis 삭제를 시도한다.
    InOrder order = inOrder(memberProfileService, refreshTokenService);

    order.verify(memberProfileService).withdraw(MEMBER_ID);
    order.verify(refreshTokenService).deleteAll(MEMBER_ID);
  }

  @Test
  @DisplayName("LOCAL 회원은 기존 비밀번호 인증 성공 후 탈퇴한다")
  void withdrawsLocalMember() {
    // given
    Member member = Member.createLocal("user@test.com", "encoded-password", "테스트");

    String memberId = member.getId();

    when(memberProfileService.findActiveMemberForUpdate(memberId)).thenReturn(member);

    when(memberLoginService.login(new LoginCommand("user@test.com", "password123!")))
        .thenReturn(new MemberLoginResult(memberId, "테스트", false, List.of("USER")));

    // when
    facade.withdrawLocal(memberId, "password123!");

    // then
    verify(memberProfileService).withdraw(memberId);
    verify(refreshTokenService).deleteAll(memberId);
  }

  @Test
  @DisplayName("탈퇴한 회원의 프로필 파일만 삭제한다")
  void cleansWithdrawnProfileImages() {
    // given
    when(memberProfileService.isWithdrawn(MEMBER_ID)).thenReturn(true);
    when(fileManagementService.findAll(FileRelatedType.MEMBER_PROFILE, MEMBER_ID))
        .thenReturn(List.of(createProfileFile()));

    // when
    facade.cleanupWithdrawnProfileImages(MEMBER_ID);

    // then
    verify(fileManagementService).delete(FileRelatedType.MEMBER_PROFILE, MEMBER_ID, List.of(1L));
  }

  @Test
  @DisplayName("탈퇴하지 않은 회원의 프로필 파일은 삭제하지 않는다")
  void skipsNonWithdrawnMemberImages() {
    // given
    when(memberProfileService.isWithdrawn(MEMBER_ID)).thenReturn(false);

    // when
    facade.cleanupWithdrawnProfileImages(MEMBER_ID);

    // then
    verifyNoInteractions(fileManagementService);
  }

  @Test
  @DisplayName("탈퇴한 회원의 등록 파일이 없으면 삭제를 호출하지 않는다")
  void skipsMissingProfileFiles() {
    // given
    when(memberProfileService.isWithdrawn(MEMBER_ID)).thenReturn(true);
    when(fileManagementService.findAll(FileRelatedType.MEMBER_PROFILE, MEMBER_ID))
        .thenReturn(List.of());

    // when
    facade.cleanupWithdrawnProfileImages(MEMBER_ID);

    // then
    verify(fileManagementService, never())
        .delete(eq(FileRelatedType.MEMBER_PROFILE), eq(MEMBER_ID), any());
  }

  @Test
  @DisplayName("파일 삭제 실패는 전파하지 않고 다음 정리 작업에서 재시도한다")
  void retriesFailedCleanup() {
    // given
    when(memberProfileService.isWithdrawn(MEMBER_ID)).thenReturn(true);
    when(fileManagementService.findAll(FileRelatedType.MEMBER_PROFILE, MEMBER_ID))
        .thenReturn(List.of(createProfileFile()));
    doThrow(new FileStorageException())
        .doNothing()
        .when(fileManagementService)
        .delete(FileRelatedType.MEMBER_PROFILE, MEMBER_ID, List.of(1L));

    when(memberProfileService.findWithdrawnMembersWithProfileFiles(""))
        .thenReturn(List.of(MEMBER_ID));
    when(memberProfileService.findWithdrawnMembersWithProfileFiles(MEMBER_ID))
        .thenReturn(List.of());

    // when
    facade.cleanupWithdrawnProfileImages(MEMBER_ID);
    facade.retryWithdrawnProfileImageCleanup();

    // then
    verify(fileManagementService, times(2))
        .delete(FileRelatedType.MEMBER_PROFILE, MEMBER_ID, List.of(1L));
  }
}
