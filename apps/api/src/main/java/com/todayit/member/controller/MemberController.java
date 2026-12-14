package com.todayit.member.controller;

import com.todayit.common.exception.InvalidRequestException;
import com.todayit.common.pagination.PageResponse;
import com.todayit.common.pagination.PaginationValidator;
import com.todayit.common.response.CommonResponse;
import com.todayit.course.service.MemberCourseQueryService;
import com.todayit.course.service.model.CourseScrapSort;
import com.todayit.course.service.model.MyCourseSort;
import com.todayit.member.controller.docs.MemberApiDocs;
import com.todayit.member.dto.request.MemberProfileRequest;
import com.todayit.member.dto.request.MemberWithdrawalRequest;
import com.todayit.member.dto.response.MemberProfileDetailResponse;
import com.todayit.member.dto.response.MemberProfileImageResponse;
import com.todayit.member.dto.response.MemberProfileResponse;
import com.todayit.member.dto.response.MyCourseCardResponse;
import com.todayit.member.dto.response.NicknameAvailabilityResponse;
import com.todayit.member.service.MemberProfileFacade;
import com.todayit.member.service.MemberProfileService;
import com.todayit.member.service.MemberWithdrawalService;
import com.todayit.member.service.SignupService;
import com.todayit.member.service.model.MemberProfileDetailsResult;
import com.todayit.member.service.model.MemberProfileResult;
import com.todayit.place.dto.response.PlaceResponse;
import com.todayit.place.service.PlaceScrapQueryService;
import com.todayit.place.service.model.PlaceScrapSort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** 회원 관련 API를 처리한다. */
@RestController
@RequestMapping("/api/v1/members")
public class MemberController implements MemberApiDocs {

  private static final Logger LOG = LoggerFactory.getLogger(MemberController.class);

  private static final int DEFAULT_PAGE = 0;
  private static final int DEFAULT_SIZE = 20;

  private final PlaceScrapQueryService placeScrapQueryService;
  private final SignupService signupService;
  private final MemberProfileFacade memberProfileFacade;
  private final MemberProfileService memberProfileService;
  private final MemberCourseQueryService memberCourseQueryService;
  private final MemberWithdrawalService memberWithdrawalService;

  /**
   * 회원 관련 API에 필요한 서비스를 받는다.
   *
   * @param signupService 회원가입 관련 서비스
   * @param placeScrapQueryService 장소 스크랩 조회 서비스
   * @param memberProfileFacade 프로필 이미지 변경 및 기존 회원 탈퇴 처리 Facade
   * @param memberProfileService 회원 프로필 변경 서비스
   * @param memberCourseQueryService 회원 작성 코스 조회 서비스
   * @param memberWithdrawalService 회원 탈퇴 본인 확인 및 소셜 연결 해제 서비스
   */
  public MemberController(
      SignupService signupService,
      PlaceScrapQueryService placeScrapQueryService,
      MemberProfileFacade memberProfileFacade,
      MemberProfileService memberProfileService,
      MemberCourseQueryService memberCourseQueryService,
      MemberWithdrawalService memberWithdrawalService) {
    this.signupService = signupService;
    this.placeScrapQueryService = placeScrapQueryService;
    this.memberProfileFacade = memberProfileFacade;
    this.memberProfileService = memberProfileService;
    this.memberCourseQueryService = memberCourseQueryService;
    this.memberWithdrawalService = memberWithdrawalService;
  }

  /**
   * 닉네임 사용 가능 여부를 확인한다.
   *
   * @param nickname 확인할 닉네임
   * @return 닉네임 사용 가능 여부
   */
  @Override
  @GetMapping("/nickname/check")
  public ResponseEntity<CommonResponse<NicknameAvailabilityResponse>> checkNickname(
      @RequestParam(required = false) String nickname) {

    boolean available = signupService.isNicknameAvailable(nickname);

    LOG.info("닉네임 중복 확인 완료: available={}", available);
    return ResponseEntity.ok(CommonResponse.success(new NicknameAvailabilityResponse(available)));
  }

  /**
   * 인증된 회원이 스크랩한 장소를 조회합니다.
   *
   * @param page 페이지 번호
   * @param sort 스크랩 장소 정렬 기준
   * @param authentication 인증된 회원 정보
   * @return 스크랩 장소 페이지
   */
  @Override
  @GetMapping("/me/scrapped-places")
  public ResponseEntity<CommonResponse<PageResponse<PlaceResponse>>> findScrappedPlaces(
      @RequestParam(defaultValue = "" + DEFAULT_PAGE) int page,
      @RequestParam(defaultValue = "LATEST") PlaceScrapSort sort,
      Authentication authentication) {
    PaginationValidator.validate(page, DEFAULT_SIZE);
    return ResponseEntity.ok(
        CommonResponse.success(
            PageResponse.from(
                placeScrapQueryService.findScrappedPlaces(
                    authentication.getName(), page, DEFAULT_SIZE, sort),
                PlaceResponse::from)));
  }

  /**
   * 인증된 회원의 프로필 이미지를 등록하거나 교체한다.
   *
   * @param file 업로드할 프로필 이미지 파일
   * @param authentication 인증된 회원 정보
   * @return 변경된 회원 프로필 이미지 정보
   */
  @Override
  @PostMapping(value = "/me/profile-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<CommonResponse<MemberProfileImageResponse>> uploadProfileImage(
      @RequestPart("file") MultipartFile file, Authentication authentication) {
    String memberId = authentication.getName();

    MemberProfileResult result = memberProfileFacade.uploadProfileImage(memberId, file);

    LOG.info("프로필 이미지 등록 완료: memberId={}", memberId);
    return ResponseEntity.ok(CommonResponse.success(MemberProfileImageResponse.from(result)));
  }

  /**
   * 로그인한 회원의 닉네임과 선호 정보를 수정한다.
   *
   * @param request 회원 프로필 수정 요청
   * @param authentication 인증된 회원 정보
   * @return 변경된 회원 프로필 정보
   */
  @Override
  @PatchMapping("/me")
  public ResponseEntity<CommonResponse<MemberProfileResponse>> updateProfile(
      @RequestBody MemberProfileRequest request, Authentication authentication) {
    MemberProfileDetailsResult result =
        memberProfileService.updateProfile(authentication.getName(), request.toCommand());

    LOG.info("회원 프로필 수정 완료: memberId={}", result.memberId());
    return ResponseEntity.ok(CommonResponse.success(MemberProfileResponse.from(result)));
  }

  /**
   * 로그인한 회원 본인의 프로필 정보를 조회한다.
   *
   * @param authentication 인증된 회원 정보
   * @return 회원 프로필 조회 응답
   */
  @Override
  @GetMapping("/me")
  public ResponseEntity<CommonResponse<MemberProfileDetailResponse>> findProfile(
      Authentication authentication) {

    MemberProfileDetailsResult result = memberProfileService.findProfile(authentication.getName());

    LOG.info("회원 프로필 조회 완료: memberId={}", result.memberId());
    return ResponseEntity.ok(CommonResponse.success(MemberProfileDetailResponse.from(result)));
  }

  /**
   * 로그인한 회원의 프로필 이미지를 삭제한다.
   *
   * @param authentication 인증된 회원 정보
   * @return 초기화된 프로필 이미지 정보
   */
  @Override
  @DeleteMapping("/me/profile-image")
  public ResponseEntity<CommonResponse<MemberProfileImageResponse>> deleteProfileImage(
      Authentication authentication) {

    MemberProfileResult result = memberProfileFacade.deleteProfileImage(authentication.getName());

    LOG.info("프로필 이미지 삭제 완료: memberId={}", result.memberId());
    return ResponseEntity.ok(CommonResponse.success(MemberProfileImageResponse.from(result)));
  }

  /**
   * 인증된 회원이 작성한 확정·공개 코스를 조회합니다.
   *
   * @param page 페이지 번호
   * @param sort 정렬 기준
   * @param authentication 인증된 회원 정보
   * @return 내 코스 카드 페이지
   */
  @Override
  @GetMapping("/me/courses")
  public ResponseEntity<CommonResponse<PageResponse<MyCourseCardResponse>>> findMyCourses(
      @RequestParam(defaultValue = "" + DEFAULT_PAGE) int page,
      @RequestParam(defaultValue = "LATEST") MyCourseSort sort,
      Authentication authentication) {
    PaginationValidator.validate(page, DEFAULT_SIZE);
    return ResponseEntity.ok(
        CommonResponse.success(
            PageResponse.from(
                memberCourseQueryService.findMyCourses(
                    authentication.getName(), page, DEFAULT_SIZE, sort),
                MyCourseCardResponse::from)));
  }

  /**
   * 인증된 회원이 스크랩한 코스를 조회합니다.
   *
   * @param page 페이지 번호
   * @param sort 스크랩 코스 정렬 기준
   * @param authentication 인증된 회원 정보
   * @return 스크랩 코스 카드 페이지
   */
  @Override
  @GetMapping("/me/scrapped-courses")
  public ResponseEntity<CommonResponse<PageResponse<MyCourseCardResponse>>> findScrappedCourses(
      @RequestParam(defaultValue = "" + DEFAULT_PAGE) int page,
      @RequestParam(defaultValue = "LATEST") CourseScrapSort sort,
      Authentication authentication) {
    PaginationValidator.validate(page, DEFAULT_SIZE);
    return ResponseEntity.ok(
        CommonResponse.success(
            PageResponse.from(
                memberCourseQueryService.findScrappedCourses(
                    authentication.getName(), page, DEFAULT_SIZE, sort),
                MyCourseCardResponse::from)));
  }

  /**
   * 로그인한 회원의 재인증 정보를 확인한 뒤 탈퇴 처리한다.
   *
   * <p>LOCAL 회원은 현재 비밀번호를, GOOGLE·KAKAO 회원은 새로 발급받은 OAuth 인가 코드와 Redirect URI를 전달한다.
   *
   * <p>프론트에서는 탈퇴용 OAuth 콜백에서 일반 로그인 API를 호출하지 않고, 받은 인가 코드를 이 API에 직접 전달해야 한다.
   *
   * <p>본인 확인 및 소셜 연결 해제에 성공하면 기존 탈퇴 Facade를 호출한다. 성공 시 응답 본문 없이 HTTP 204를 반환한다.
   *
   * @param request 가입 방식에 따른 탈퇴 인증 정보
   * @param authentication 인증된 Today-it 회원 정보
   * @return 응답 본문 없음
   * @throws InvalidRequestException 탈퇴 인증 정보가 없거나 잘못된 경우
   */
  @Override
  @PostMapping(value = "/me", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<Void> withdraw(
      @RequestBody MemberWithdrawalRequest request, Authentication authentication) {

    // 요청값 형식을 검증한 뒤 Service 전용 Command로 변환한다.
    request.validate();

    String memberId = authentication.getName();
    memberWithdrawalService.withdraw(memberId, request.toCommand());

    LOG.info("회원 탈퇴 처리 완료: memberId={}", memberId);
    return ResponseEntity.noContent().build();
  }
}
