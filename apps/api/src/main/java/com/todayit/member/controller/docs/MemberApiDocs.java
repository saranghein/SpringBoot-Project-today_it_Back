package com.todayit.member.controller.docs;

import com.todayit.common.openapi.OpenApiConfig;
import com.todayit.common.pagination.PageResponse;
import com.todayit.common.response.CommonResponse;
import com.todayit.common.response.ErrorResponse;
import com.todayit.course.service.model.CourseScrapSort;
import com.todayit.course.service.model.MyCourseSort;
import com.todayit.member.dto.request.MemberProfileRequest;
import com.todayit.member.dto.request.MemberWithdrawalRequest;
import com.todayit.member.dto.response.MemberProfileDetailResponse;
import com.todayit.member.dto.response.MemberProfileImageResponse;
import com.todayit.member.dto.response.MemberProfileResponse;
import com.todayit.member.dto.response.MyCourseCardResponse;
import com.todayit.member.dto.response.NicknameAvailabilityResponse;
import com.todayit.place.dto.response.PlaceResponse;
import com.todayit.place.service.model.PlaceScrapSort;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.multipart.MultipartFile;

/** 회원의 닉네임, 스크랩 장소, 프로필 및 회원 탈퇴 관련 API 명세이다. */
@Tag(name = "회원", description = "닉네임 확인, 스크랩 장소, 회원 프로필 및 회원 탈퇴 API")
public interface MemberApiDocs {

  /**
   * 닉네임의 사용 가능 여부를 확인한다.
   *
   * @param nickname 확인할 닉네임
   * @return 닉네임 사용 가능 여부
   */
  @Operation(
      summary = "닉네임 중복 확인",
      description =
          """
          닉네임 사용 가능 여부를 확인합니다.

          - `nickname`: 앞뒤 공백 제거 후 한글, 영문, 숫자로 구성된 2~8자입니다.
          - 금칙어를 검사하며 이미 사용 중인 닉네임은 오류가 아닌 `available: false`로 반환합니다.
          - 영문 대소문자를 구분하지 않고 중복 여부를 확인합니다.
          - 회원가입 및 프로필 수정 시에는 닉네임 사용 가능 여부를 다시 검증합니다.
          """)
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "닉네임 확인 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples = {
                  @ExampleObject(
                      name = "사용 가능",
                      value =
                          """
                          {
                            "success": true,
                            "data": {
                              "available": true
                            }
                          }
                          """),
                  @ExampleObject(
                      name = "이미 사용 중",
                      value =
                          """
                          {
                            "success": true,
                            "data": {
                              "available": false
                            }
                          }
                          """)
                })),
    @ApiResponse(
        responseCode = "400",
        description = "닉네임 누락, 형식 오류 또는 금칙어 사용",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "닉네임 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"닉네임은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 길이 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"닉네임은 2자 이상 8자 이하이어야 합니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"닉네임은 한글, 영문, 숫자만 사용할 수 있습니다.\"}"),
                  @ExampleObject(
                      name = "금칙어",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"사용할 수 없는 닉네임입니다.\"}")
                }))
  })
  ResponseEntity<CommonResponse<NicknameAvailabilityResponse>> checkNickname(
      @Parameter(
              description =
                  """
                            사용 가능 여부를 확인할 닉네임입니다.

                            - 앞뒤 공백을 제거한 뒤 2~8자여야 합니다.
                            - 한글, 영문, 숫자만 허용됩니다.
                            """,
              example = "오잇러버",
              required = true)
          String nickname);

  /**
   * 인증된 회원이 스크랩한 장소를 페이지 단위로 조회한다.
   *
   * @param page 페이지 번호 (기본값 0)
   * @param sort 스크랩 정렬 기준 (기본값 LATEST)
   * @param authentication 인증된 회원 정보
   * @return 스크랩 장소 목록과 페이지 정보
   */
  @Operation(
      summary = "내 스크랩 장소 조회",
      description =
          """
                    로그인한 회원이 스크랩한 장소 목록을 조회합니다.

                    - `page`: 페이지 번호 (0부터 시작, 기본값 `0`, 페이지 크기는 `20` 고정)
                    - `sort`: 정렬 기준 (`LATEST`: 최근 스크랩순, `OLDEST`: 오래된 스크랩순, 기본값 `LATEST`)
                    - 비활성화되었거나 삭제된 장소는 목록에서 제외됩니다.
                    """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "스크랩 장소 조회 성공",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":true,\"data\":{\"content\":[{\"placeId\":1,\"name\":\"오늘의 식당\",\"latitude\":37.57,\"longitude\":126.985,\"address\":\"서울특별시 종로구 종로 1\",\"category\":\"RESTAURANT\",\"viewCount\":15,\"imageUrls\":[\"https://example.com/place.jpg\"]}],\"page\":0,\"size\":20,\"totalElements\":1,\"totalPages\":1}}"))),
    @ApiResponse(
        responseCode = "400",
        description = "잘못된 페이지 요청",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"INVALID_PAGINATION\",\"message\":\"페이지 요청값이 올바르지 않습니다.\"}"))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 필요",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"AUTHENTICATION_REQUIRED\",\"message\":\"인증이 필요합니다.\"}")))
  })
  ResponseEntity<CommonResponse<PageResponse<PlaceResponse>>> findScrappedPlaces(
      @Parameter(
              description =
                  """
                            페이지 번호입니다.

                            - 0부터 시작하며 생략하면 기본값은 `0`입니다.
                            - 페이지당 결과 개수(`size`)는 `20`으로 고정됩니다.
                            """,
              example = "0",
              schema = @Schema(minimum = "0", defaultValue = "0"))
          int page,
      @Parameter(
              description =
                  """
                            정렬 기준입니다.

                            - 생략하면 기본값은 `LATEST`입니다.
                            - `LATEST`: 최근 스크랩순
                            - `OLDEST`: 오래된 스크랩순
                            """,
              example = "LATEST",
              schema = @Schema(defaultValue = "LATEST"))
          PlaceScrapSort sort,
      @Parameter(hidden = true) Authentication authentication);

  /**
   * 인증된 회원의 프로필 이미지를 등록하거나 교체한다.
   *
   * @param file 업로드할 이미지 파일
   * @param authentication 인증된 회원 정보
   * @return 변경된 프로필 이미지 정보
   */
  @Operation(
      summary = "프로필 이미지 등록 및 변경",
      description =
          """
          로그인한 회원의 프로필 이미지를 등록하거나 교체합니다.

          - `Content-Type`: `multipart/form-data` 형식입니다.
          - `file`: 필수 이미지 파일 1개를 전달합니다.
          - 허용 확장자: `jpg`, `jpeg`, `png`, `webp`. 최대 파일 크기는 10MB입니다.
          - 파일명, 크기, 확장자, MIME 타입과 실제 파일 형식을 검증합니다.
          - `PROFILE_IMAGE` 약관에 동의한 활성 회원만 등록할 수 있습니다.
          - 기존 이미지가 있으면 교체하며 파일 메타데이터와 회원의 프로필 URL을 함께 저장합니다.
          - 등록 결과의 `profileImage`는 새 이미지 URL입니다.
          - 이미지 삭제는 `DELETE /api/v1/members/me/profile-image`를 사용합니다.
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "프로필 이미지 등록 또는 교체 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                                                          {
                                                            "success": true,
                                                            "data": {
                                                              "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                                              "profileImage": "https://example.com/profile.png",
                                                              "updatedAt": "2026-11-13T08:00:00"
                                                            }
                                                          }
                                                          """))),
    @ApiResponse(
        responseCode = "400",
        description = "파일 누락, 파일명·크기·형식 오류 또는 프로필 이미지 약관 미동의",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "파일 파트 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "파일명 오류",
                      value =
                          "{\"success\":false,\"code\":\"FILE_INVALID_NAME\",\"message\":\"유효한 원본 파일명이 필요합니다.\"}"),
                  @ExampleObject(
                      name = "빈 파일 또는 파일 크기 오류",
                      value =
                          "{\"success\":false,\"code\":\"FILE_INVALID_SIZE\",\"message\":\"파일 크기가 허용 범위를 벗어났습니다.\"}"),
                  @ExampleObject(
                      name = "지원하지 않는 확장자",
                      value =
                          "{\"success\":false,\"code\":\"FILE_UNSUPPORTED_EXTENSION\",\"message\":\"허용 확장자는 jpg/jpeg/png/webp/pdf입니다.\"}"),
                  @ExampleObject(
                      name = "이미지가 아닌 파일",
                      value =
                          "{\"success\":false,\"code\":\"FILE_PROFILE_IMAGE_REQUIRED\",\"message\":\"프로필에는 이미지만 업로드할 수 있습니다.\"}"),
                  @ExampleObject(
                      name = "MIME 불일치",
                      value =
                          "{\"success\":false,\"code\":\"FILE_MIME_MISMATCH\",\"message\":\"확장자와 MIME이 일치하지 않습니다.\"}"),
                  @ExampleObject(
                      name = "실제 파일 형식 불일치",
                      value =
                          "{\"success\":false,\"code\":\"FILE_CONTENT_MISMATCH\",\"message\":\"파일의 실제 형식이 확장자 및 MIME과 일치하지 않습니다.\"}"),
                  @ExampleObject(
                      name = "프로필 이미지 약관 미동의",
                      value =
                          "{\"success\":false,\"code\":\"PROFILE_IMAGE_CONSENT_REQUIRED\",\"message\":\"프로필 이미지 등록을 위한 약관 동의가 필요합니다.\"}")
                })),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 필요",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"AUTHENTICATION_REQUIRED\",\"message\":\"인증이 필요합니다.\"}"))),
    @ApiResponse(
        responseCode = "404",
        description = "회원을 찾을 수 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"MEMBER_NOT_FOUND\",\"message\":\"회원을 찾을 수 없습니다.\"}"))),
    @ApiResponse(
        responseCode = "413",
        description = "Multipart 파일 또는 요청 크기 제한 초과",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"PAYLOAD_TOO_LARGE\",\"message\":\"요청 크기가 허용 범위를 초과했습니다.\"}"))),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}"))),
    @ApiResponse(
        responseCode = "500",
        description = "파일 읽기 실패 또는 외부 저장소 업로드 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "파일 읽기 실패",
                      value =
                          "{\"success\":false,\"code\":\"FILE_READ_FAILED\",\"message\":\"업로드 파일을 읽을 수 없습니다.\"}"),
                  @ExampleObject(
                      name = "파일 저장소 오류",
                      value =
                          "{\"success\":false,\"code\":\"FILE_STORAGE_FAILED\",\"message\":\"파일 저장소 작업에 실패했습니다.\"}")
                }))
  })
  ResponseEntity<CommonResponse<MemberProfileImageResponse>> uploadProfileImage(
      @Parameter(
              description =
                  """
                            업로드할 프로필 이미지 파일입니다.

                            - 허용 확장자: `jpg`, `jpeg`, `png`, `webp`
                            - 최대 파일 크기: `10MB`
                            """,
              required = true)
          MultipartFile file,
      @Parameter(hidden = true) Authentication authentication);

  /**
   * 로그인한 회원의 프로필 정보를 수정한다.
   *
   * @param request 회원 프로필 수정 요청
   * @param authentication 인증된 회원 정보
   * @return 변경된 회원 프로필 정보
   */
  @Operation(
      summary = "회원 프로필 수정",
      description =
          """
          로그인한 회원의 닉네임, 선호 지역 및 선호 테마를 수정합니다.

          ### 수정 요청
          - 요청에서 생략하거나 `null`로 전달한 항목은 기존 값을 유지합니다. 수정할 항목이 모두 생략되거나 `null`이면 오류를 반환합니다.
          - `nickname`: 앞뒤 공백 제거 후 한글, 영문, 숫자 2~8자입니다. 금칙어와 중복 닉네임은 사용할 수 없습니다.
          - 닉네임 최초 변경은 허용하며 이후 실제 변경은 마지막 변경일부터 90일이 지나야 가능합니다. 기존 닉네임과 대소문자만 다른 경우 변경하지 않습니다.
          - `preferredRegions`: 지정된 30개 지역 중 최대 1개를 선택합니다. `sidoCode`(2자리), `sigunguCode`(3자리) 문자열을 객체 배열로 전달합니다.
          - `preferredRegions: []`: 선호 지역 선택을 해제합니다.
          - `preferredThemes`: 코스 콘셉트와 동일한 테마 이름을 중복 없이 최대 2개 선택합니다.
          - `preferredThemes: []`: 선호 테마 선택을 해제합니다.
          - 선호 지역 또는 테마를 새로 저장하려면 `PREFERENCE` 약관 동의가 필요합니다.
          - 프로필 이미지는 별도의 이미지 등록·삭제 API에서 관리합니다.

          ### 선택 가능한 선호 지역 코드 (시도/시군구)
          - 서울: 마포구(11/440), 성동구(11/200), 강남구(11/680), 송파구(11/710), 종로구(11/110), 용산구(11/170), 영등포구(11/560), 중구(11/140), 서초구(11/650), 광진구(11/215)
          - 경기: 수원시 팔달구(41/115), 성남시 분당구(41/135), 고양시 일산동구(41/285), 파주시(41/480), 가평군(41/820)
          - 인천: 연수구(28/185)
          - 부산: 수영구(26/500), 해운대구(26/350), 부산진구(26/230)
          - 강원: 강릉시(51/150), 속초시(51/210), 춘천시(51/110)
          - 제주: 제주시(50/110), 서귀포시(50/130)
          - 기타: 경주시(47/130), 전주시 완산구(52/111), 여수시(12/130), 대전 중구(30/140), 대구 중구(27/110), 천안시 동남구(44/131)
          """,
      requestBody =
          @RequestBody(
              required = true,
              description = "변경할 항목만 포함해 전달합니다.",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = MemberProfileRequest.class),
                      examples = {
                        @ExampleObject(
                            name = "선호 지역 1개 선택",
                            value =
                                """
                                                                      {
                                                                        "preferredRegions": [
                                                                          {
                                                                            "sidoCode": "11",
                                                                            "sigunguCode": "440"
                                                                          }
                                                                        ]
                                                                      }
                                                                      """),
                        @ExampleObject(
                            name = "선호 지역 선택 해제",
                            value =
                                """
                                                                      {
                                                                        "preferredRegions": []
                                                                      }
                                                                      """),
                        @ExampleObject(
                            name = "선호 테마만 변경",
                            value =
                                """
                                                                      {
                                                                        "preferredThemes": ["조용함", "로맨틱"]
                                                                      }
                                                                      """),
                        @ExampleObject(
                            name = "닉네임과 선호정보 함께 변경",
                            value =
                                """
                                                                      {
                                                                        "nickname": "새닉네임",
                                                                        "preferredRegions": [
                                                                          {
                                                                            "sidoCode": "11",
                                                                            "sigunguCode": "440"
                                                                          }
                                                                        ],
                                                                        "preferredThemes": ["조용함", "로맨틱"]
                                                                      }
                                                                      """)
                      })),
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "회원 프로필 수정 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": true,
                              "data": {
                                "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                "nickname": "새닉네임",
                                "profileImage": null,
                                "preferredRegions": [
                                  {
                                    "sidoCode": "11",
                                    "sigunguCode": "110"
                                  }
                                ],
                                "preferredThemes": [
                                  "조용함",
                                  "로맨틱"
                                ],
                                "updatedAt": "2026-11-09T04:00:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "400",
        description = "입력값 오류, 선호 지역·테마 개수 초과, 닉네임 변경 주기 위반 또는 선호정보 약관 미동의",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "수정 항목 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\","
                              + "\"message\":\"수정할 회원정보가 없습니다.\"}"),
                  @ExampleObject(
                      name = "선호 지역 개수 초과",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\","
                              + "\"message\":\"선호 지역은 1개만 선택할 수 있습니다.\"}"),
                  @ExampleObject(
                      name = "선호 테마 개수 초과",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\","
                              + "\"message\":\"선호 테마는 최대 2개까지 선택할 수 있습니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 변경 주기 위반",
                      value =
                          "{\"success\":false,\"code\":\"NICKNAME_CHANGE_TOO_SOON\","
                              + "\"message\":\"닉네임은 마지막 변경 후 90일이 지나야 다시 변경할 수 있습니다.\"}"),
                  @ExampleObject(
                      name = "선호정보 약관 미동의",
                      value =
                          "{\"success\":false,\"code\":\"PREFERENCE_CONSENT_REQUIRED\","
                              + "\"message\":\"선호정보 저장을 위한 약관 동의가 필요합니다.\"}"),
                  @ExampleObject(
                      name = "선호 테마 중복",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\","
                              + "\"message\":\"선호 테마를 중복 선택할 수 없습니다.\"}"),
                  @ExampleObject(
                      name = "등록되지 않은 선호 테마",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\","
                              + "\"message\":\"지원하지 않는 코스 콘셉트입니다.\"}"),
                  @ExampleObject(
                      name = "선호 테마 목록 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\","
                              + "\"message\":\"선호 테마 목록이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "요청 본문 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\","
                              + "\"message\":\"요청값이 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "선호 지역 코드 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\","
                              + "\"message\":\"선호 지역 코드가 올바르지 않습니다.\"}"),
                  @ExampleObject(
                      name = "빈 닉네임",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"닉네임은 필수입니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 금칙어",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"사용할 수 없는 닉네임입니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 길이 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\","
                              + "\"message\":\"닉네임은 2자 이상 8자 이하이어야 합니다.\"}"),
                  @ExampleObject(
                      name = "닉네임 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\","
                              + "\"message\":\"닉네임은 한글, 영문, 숫자만 사용할 수 있습니다.\"}"),
                  @ExampleObject(
                      name = "존재하지 않거나 선택할 수 없는 선호 지역",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REGION_PATH\","
                              + "\"message\":\"지역 필터 값이 올바르지 않습니다.\"}")
                })),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 필요",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"AUTHENTICATION_REQUIRED\",\"message\":\"인증이 필요합니다.\"}"))),
    @ApiResponse(
        responseCode = "404",
        description = "회원을 찾을 수 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"MEMBER_NOT_FOUND\","
                                + "\"message\":\"회원을 찾을 수 없습니다.\"}"))),
    @ApiResponse(
        responseCode = "409",
        description = "닉네임 중복",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"NICKNAME_ALREADY_EXISTS\","
                                + "\"message\":\"이미 사용 중인 닉네임입니다.\"}"))),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}")))
  })
  ResponseEntity<CommonResponse<MemberProfileResponse>> updateProfile(
      MemberProfileRequest request, @Parameter(hidden = true) Authentication authentication);

  /**
   * 로그인한 회원 본인의 프로필 정보를 조회한다.
   *
   * @param authentication 인증된 회원 정보
   * @return 회원 프로필 조회 응답
   */
  @Operation(
      summary = "회원 프로필 조회",
      description =
          """
          로그인한 회원 본인의 프로필 정보를 조회합니다.

          - `email`: 본인 조회에서만 반환하며 소셜 회원은 `null`입니다.
          - `profileImage`: 등록한 프로필 이미지가 없으면 `null`을 반환합니다.
          - `preferredRegions`, `preferredThemes`: 설정하지 않은 항목은 빈 배열(`[]`)을 반환합니다.
          - 선호 테마는 코스 콘셉트와 동일한 테마 이름으로 최대 2개를 선택한 순서대로 반환합니다.
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "회원 프로필 조회 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": true,
                              "data": {
                                "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                "email": "test@example.com",
                                "nickname": "테스트회원",
                                "profileImage": null,
                                "preferredRegions": [],
                                "preferredThemes": [],
                                "updatedAt": "2026-11-09T04:00:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 필요",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"AUTHENTICATION_REQUIRED\",\"message\":\"인증이 필요합니다.\"}"))),
    @ApiResponse(
        responseCode = "404",
        description = "회원을 찾을 수 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"MEMBER_NOT_FOUND\",\"message\":\"회원을 찾을 수 없습니다.\"}")))
  })
  ResponseEntity<CommonResponse<MemberProfileDetailResponse>> findProfile(
      @Parameter(hidden = true) Authentication authentication);

  /**
   * 로그인한 회원의 프로필 이미지를 삭제한다.
   *
   * @param authentication 인증된 회원 정보
   * @return 기본 이미지로 복원된 회원 프로필 정보
   */
  @Operation(
      summary = "프로필 이미지 삭제",
      description =
          """
          로그인한 회원 본인의 프로필 이미지를 삭제하고 기본 이미지로 복원합니다.

          - 별도의 요청 본문은 필요하지 않습니다.
          - 삭제 후 `profileImage`는 `null`이며 프론트엔드에서 기본 이미지를 표시합니다.
          - 이미 기본 이미지인 경우에도 성공하며 기존 `updatedAt`을 유지합니다.
          - 닉네임과 선호 정보는 변경하지 않습니다.
          - 프로필 URL 초기화 후 외부 파일과 메타데이터를 정리합니다. 외부 저장소 삭제 오류가 발생해도 초기화된 프로필은 유지될 수 있으므로 조회 후 다시 삭제할 수 있습니다.
          """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "프로필 이미지 삭제 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            """
                            {
                              "success": true,
                              "data": {
                                "memberId": "123e4567-e89b-12d3-a456-426614174000",
                                "profileImage": null,
                                "updatedAt": "2026-11-10T05:00:00"
                              }
                            }
                            """))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 필요",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"AUTHENTICATION_REQUIRED\",\"message\":\"인증이 필요합니다.\"}"))),
    @ApiResponse(
        responseCode = "404",
        description = "회원 또는 삭제할 프로필 파일을 찾을 수 없음",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "회원을 찾을 수 없음",
                      value =
                          "{\"success\":false,\"code\":\"MEMBER_NOT_FOUND\",\"message\":\"회원을 찾을 수 없습니다.\"}"),
                  @ExampleObject(
                      name = "삭제할 프로필 파일을 찾을 수 없음",
                      value =
                          "{\"success\":false,\"code\":\"FILE_NOT_FOUND\",\"message\":\"대상에 연결된 파일을 찾을 수 없습니다.\"}")
                })),
    @ApiResponse(
        responseCode = "500",
        description = "외부 파일 저장소 삭제 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,"
                                + "\"code\":\"FILE_STORAGE_FAILED\","
                                + "\"message\":\"파일 저장소 작업에 실패했습니다.\"}")))
  })
  ResponseEntity<CommonResponse<MemberProfileImageResponse>> deleteProfileImage(
      @Parameter(hidden = true) Authentication authentication);

  /**
   * 인증된 회원이 작성한 코스 목록을 조회합니다.
   *
   * @param page 페이지 번호 (기본값 0)
   * @param sort 정렬 기준 (기본값 LATEST)
   * @param authentication 인증된 회원 정보
   * @return 내 코스 카드 목록과 페이지 정보
   */
  @Operation(
      summary = "내 코스 조회",
      description =
          """
                    로그인한 회원이 작성한 코스 목록을 조회합니다.

                    삭제되지 않은 확정·공개 코스만 조회하며 임시저장·비공개 코스는 목록과 전체 건수에서 제외합니다.
                    - `page`: 페이지 번호 (0부터 시작, 기본값 `0`, 페이지 크기는 `20` 고정)
                    - `sort`: 정렬 기준 (`LATEST`: 최신순, `OLDEST`: 오래된순, 기본값 `LATEST`)
                    """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "내 코스 조회 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":true,\"data\":{\"content\":[{\"courseId\":1,\"title\":\"데이트 코스\",\"status\":\"ACTIVE\",\"visibility\":\"PUBLIC\",\"places\":[{\"order\":1,\"placeId\":10,\"name\":\"장소 1\",\"category\":\"CAFE_DESSERT\",\"imageUrl\":\"https://example.com/place-1.jpg\"},{\"order\":2,\"placeId\":20,\"name\":\"장소 2\",\"category\":\"RESTAURANT\",\"imageUrl\":\"https://example.com/place-2.jpg\"}],\"placeCount\":2,\"sidoName\":\"서울특별시\",\"sigunguName\":\"종로구\",\"themes\":[\"로맨틱\"],\"likeCount\":5,\"startAt\":\"2026-11-24T10:00:00\",\"endAt\":\"2026-11-24T18:00:00\",\"createdAt\":\"2026-11-24T09:00:00\",\"updatedAt\":\"2026-11-24T12:00:00\"}],\"page\":0,\"size\":20,\"totalElements\":1,\"totalPages\":1}}"))),
    @ApiResponse(
        responseCode = "400",
        description = "잘못된 페이지 요청",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"INVALID_PAGINATION\",\"message\":\"페이지 요청값이 올바르지 않습니다.\"}"))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 필요",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"AUTHENTICATION_REQUIRED\",\"message\":\"인증이 필요합니다.\"}")))
  })
  ResponseEntity<CommonResponse<PageResponse<MyCourseCardResponse>>> findMyCourses(
      @Parameter(
              description =
                  """
                            페이지 번호입니다.

                            - 0부터 시작하며 생략하면 기본값은 `0`입니다.
                            - 페이지당 결과 개수(`size`)는 `20`으로 고정됩니다.
                            """,
              example = "0",
              schema = @Schema(minimum = "0", defaultValue = "0"))
          int page,
      @Parameter(
              description =
                  """
                            정렬 기준입니다.

                            - 생략하면 기본값은 `LATEST`입니다.
                            - `LATEST`: 최신순 (최근 생성순)
                            - `OLDEST`: 오래된순 (오래된 생성순)
                            """,
              example = "LATEST",
              schema = @Schema(defaultValue = "LATEST"))
          MyCourseSort sort,
      @Parameter(hidden = true) Authentication authentication);

  /**
   * 인증된 회원이 스크랩한 코스 목록을 조회합니다.
   *
   * @param page 페이지 번호 (기본값 0)
   * @param sort 스크랩 정렬 기준 (기본값 LATEST)
   * @param authentication 인증된 회원 정보
   * @return 스크랩 코스 카드 목록과 페이지 정보
   */
  @Operation(
      summary = "내 스크랩 코스 조회",
      description =
          """
                    로그인한 회원이 활성 상태로 스크랩한 코스 목록을 조회합니다.

                    - `page`: 페이지 번호 (0부터 시작, 기본값 `0`, 페이지 크기는 `20` 고정)
                    - `sort`: 정렬 기준 (`LATEST`: 최근 스크랩순, `OLDEST`: 오래된 스크랩순, 기본값 `LATEST`)
                    - 타인의 비공개 코스이거나 임시저장·삭제된 코스는 목록에서 제외됩니다.
                    """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH))
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "스크랩 코스 조회 성공",
        useReturnTypeSchema = true,
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":true,\"data\":{\"content\":[{\"courseId\":1,\"title\":\"데이트 코스\",\"status\":\"ACTIVE\",\"visibility\":\"PUBLIC\",\"places\":[{\"order\":1,\"placeId\":10,\"name\":\"장소 1\",\"category\":\"CAFE_DESSERT\",\"imageUrl\":\"https://example.com/place-1.jpg\"},{\"order\":2,\"placeId\":20,\"name\":\"장소 2\",\"category\":\"RESTAURANT\",\"imageUrl\":\"https://example.com/place-2.jpg\"}],\"placeCount\":2,\"sidoName\":\"서울특별시\",\"sigunguName\":\"종로구\",\"themes\":[\"로맨틱\"],\"likeCount\":5,\"startAt\":\"2026-11-24T10:00:00\",\"endAt\":\"2026-11-24T18:00:00\",\"createdAt\":\"2026-11-24T09:00:00\",\"updatedAt\":\"2026-11-24T12:00:00\"}],\"page\":0,\"size\":20,\"totalElements\":1,\"totalPages\":1}}"))),
    @ApiResponse(
        responseCode = "400",
        description = "잘못된 페이지 요청",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"INVALID_PAGINATION\",\"message\":\"페이지 요청값이 올바르지 않습니다.\"}"))),
    @ApiResponse(
        responseCode = "401",
        description = "Access Token 인증 필요",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"AUTHENTICATION_REQUIRED\",\"message\":\"인증이 필요합니다.\"}")))
  })
  ResponseEntity<CommonResponse<PageResponse<MyCourseCardResponse>>> findScrappedCourses(
      @Parameter(
              description =
                  """
                            페이지 번호입니다.

                            - 0부터 시작하며 생략하면 기본값은 `0`입니다.
                            - 페이지당 결과 개수(`size`)는 `20`으로 고정됩니다.
                            """,
              example = "0",
              schema = @Schema(minimum = "0", defaultValue = "0"))
          int page,
      @Parameter(
              description =
                  """
                            정렬 기준입니다.

                            - 생략하면 기본값은 `LATEST`입니다.
                            - `LATEST`: 최근 스크랩순
                            - `OLDEST`: 오래된 스크랩순
                            """,
              example = "LATEST",
              schema = @Schema(defaultValue = "LATEST"))
          CourseScrapSort sort,
      @Parameter(hidden = true) Authentication authentication);

  /**
   * 가입 방식에 따른 재인증 후 회원을 탈퇴 처리한다.
   *
   * <p>프론트에서는 다음 순서로 처리해야 한다.
   *
   * <ol>
   *   <li>LOCAL 회원은 현재 비밀번호를 입력받는다.
   *   <li>KAKAO 회원은 카카오 OAuth 인증을 다시 수행한다.
   *   <li>GOOGLE 회원은 구글 OAuth 인증을 다시 수행한다.
   *   <li>소셜 OAuth 콜백에서 받은 인가 코드를 일반 로그인 API가 아닌 이 API로 전달한다.
   *   <li>OAuth 인증에 사용한 Redirect URI를 인가 코드와 함께 전달한다.
   *   <li>HTTP 204 응답을 받은 경우에만 Today-it 로그인 정보를 제거하고 로그아웃 화면으로 이동한다.
   * </ol>
   *
   * <p>백엔드는 현재 회원과 재인증한 계정의 고유 ID를 비교한 뒤 소셜 연결을 해제한다. 회원 개인정보 파기, 이용 권한 제거 및 Redis 세션 삭제는 기존 탈퇴
   * Facade에서 처리한다.
   *
   * <p>기존 코스와 유효한 반응 데이터는 유지하며, 코스 상세 조회 시 탈퇴 회원의 작성자 표시명은 ToDayIt, 프로필 이미지 URL은 null로 반환한다.
   *
   * @param request LOCAL 비밀번호 또는 소셜 OAuth 인가 코드와 Redirect URI
   * @param authentication 인증된 Today-it 회원 정보
   * @return 응답 본문 없음
   */
  @Operation(
      summary = "회원 탈퇴",
      description =
          """
                              로그인한 회원의 본인 확인과 소셜 연결 해제를 수행한 뒤 계정을 탈퇴 처리합니다.

                              ### 요청 및 인증 조건
                              - Authorization 헤더에 유효한 Today-it Access Token을 전달해야 합니다.
                              - `Content-Type`: `application/json`입니다.
                              - 요청 본문은 필수입니다.
                              - 가입 방식은 서버에서 현재 회원의 `provider`를 조회해 판단합니다.
                              - password와 소셜 인증 정보를 함께 전달할 수 없습니다.
                              - 별도의 `reauthToken`은 발급하거나 사용하지 않습니다.

                              ### LOCAL 회원
                              - 현재 비밀번호를 password 필드에 전달합니다.
                              - authorizationCode와 redirectUri는 전달하지 않습니다.
                              - 기존 LOCAL 로그인 비밀번호 검증, 실패 횟수 및 잠금 정책을 재사용합니다.
                              - 탈퇴 인증에 성공해도 새로운 로그인 토큰을 발급하지 않습니다.
                              - 현재 비밀번호는 UTF-8 기준 최대 72바이트입니다.
                              - 비밀번호가 올바르지 않으면 failureCount와 maxFailureCount를 반환합니다.
                              - 로그인 실패 횟수는 일반 로그인과 공유하며, 5회 실패하면 계정이 잠깁니다.

                              ### KAKAO 회원
                              - 프론트에서 기존 카카오 OAuth 인가 코드 발급 과정을 다시 수행합니다.
                              - 가능하면 prompt=login을 지정해 카카오 계정 로그인 화면을 다시 요청합니다.
                              - OAuth 요청에 사용한 Redirect URI는 백엔드의 허용 목록에 등록되어 있어야 합니다.
                              - 콜백에서 받은 인가 코드를 authorizationCode에 전달합니다.
                              - 인가 코드 발급 때 사용한 Redirect URI를 redirectUri에 동일하게 전달합니다.
                              - 백엔드는 기존 KakaoOAuthClient로 Access Token과 사용자 고유 ID를 조회합니다.
                              - 사용자 ID가 현재 회원의 providerUserId와 같아야 연결 해제를 진행합니다.
                              - 동일 계정이면 Kakao Unlink API로 연결을 끊습니다.
                              - 카카오 Admin Key는 사용하지 않습니다.

                              ### GOOGLE 회원
                              - 프론트에서 기존 구글 OAuth 인가 코드 발급 과정을 다시 수행합니다.
                              - 콜백에서 받은 인가 코드와 동일한 Redirect URI를 전달합니다.
                              - 기존 GoogleOAuthClient로 ID Token의 서명, 발급자, audience, azp 등을 검증합니다.
                              - 검증된 Google sub가 현재 회원의 providerUserId와 일치해야 합니다.
                              - 동일 계정이면 새로 발급받은 Google Access Token으로 OAuth 권한을 철회합니다.
                              - 구글 계정 선택만으로 비밀번호 재입력까지 보장되는 것은 아닙니다.

                              ### 프론트엔드 OAuth 콜백 처리
                              1. 탈퇴 버튼 클릭 전 현재 Today-it 로그인 세션을 유지합니다.
                              2. 기존 OAuth 인가 요청에 state를 생성해 전달하고, 탈퇴 목적을 구분합니다.
                              3. OAuth 콜백에서 state가 기존 요청과 일치하는지 확인합니다.
                              4. 탈퇴용 콜백에서는 일반 소셜 로그인 API를 호출하지 않습니다.
                              5. POST /api/v1/members/me에 authorizationCode와 redirectUri를 전달합니다.
                              6. 요청에는 기존 Today-it Access Token도 반드시 포함합니다.
                              7. HTTP 204가 반환되면 프론트에 저장된 Today-it 토큰과 회원 상태를 정리합니다.
                              8. 인증 실패나 연결 해제 실패 시 탈퇴 완료로 표시하지 않습니다.

                              ### 프론트엔드 추가 주의사항
                              - OAuth state는 예측하기 어려운 값으로 생성하고 탈퇴 요청과 연결해 보관합니다.
                              - 콜백에서 state 검증에 성공하면 사용한 state를 제거하여 재사용하지 않습니다.
                              - OAuth 인가 코드는 일회용이므로 일반 로그인 API와 탈퇴 API에 중복 전달하지 않습니다.
                              - OAuth 인가 코드를 사용한 뒤 요청이 실패하면 새 OAuth 인가 요청부터 다시 시작합니다.
                              - HTTP 204는 응답 본문이 없으므로 JSON 파싱을 시도하지 않습니다.
                              - 응답이 204가 아니면 프론트에서 임의로 회원 탈퇴 완료 상태로 변경하지 않습니다.
                              - 다만 연결 해제 결과가 불확실한 서버 오류에서는 무조건 재시도하지 말고 사용자에게 재인증 또는 고객지원 안내를 제공해야 합니다.

                              ### 성공 처리
                              - LOCAL 회원은 비밀번호 검증 후 탈퇴합니다.
                              - 소셜 회원은 계정 일치 확인 및 연결 해제 후 탈퇴합니다.
                              - 회원 계정을 비활성화하고 탈퇴 시각을 기록합니다.
                              - 이메일, 비밀번호 해시, 소셜 계정 식별자 및 선호정보를 제거합니다.
                              - 기존 닉네임을 제거합니다.
                              - 회원 프로필 이미지 참조를 기본 이미지로 초기화합니다.
                              - 회원 탈퇴 완료 후 등록된 프로필 이미지 원본과 파일 메타데이터를 삭제합니다.
                              - 외부 파일 삭제에 실패하면 기존 파일 정보를 기준으로 재시도합니다.
                              - 회원에게 부여된 서비스 이용 권한을 제거합니다.
                              - LOCAL 회원의 비밀번호 재설정 인증정보와 로그인 실패 기록을 제거합니다.
                              - 기존 회원가입 인증번호 및 발급된 이메일·소셜 가입 토큰을 무효화합니다.
                              - 동일 계정으로 재가입하려면 새로운 인증 절차를 진행해야 합니다.
                              - 이메일 발송 제한은 기존 만료 정책을 유지합니다.
                              - 모든 기기의 로그인 세션을 종료하며 기존 Access Token과 Refresh Token은 사용할 수 없습니다.
                              - 공개 상태의 확정 코스는 유지합니다.
                              - 기존 코스와 반응 데이터의 참조 관계는 유지합니다.
                              - 코스 공개 범위 및 소유권은 변경하지 않습니다.
                              - 탈퇴 회원의 코스 상세 조회 시 작성자 표시명은 ToDayIt으로 반환합니다.
                              - 탈퇴 회원의 코스 작성자 프로필 이미지 URL은 null로 반환합니다.
                              - 유지되는 코스에 등록된 유효한 좋아요와 스크랩 반응은 유지합니다.
                              - 다른 회원이 복사한 코스는 원본과 독립적으로 유지합니다.
                              - 유지 데이터의 참조 관계를 위해 탈퇴 회원의 내부 식별자는 보존합니다.
                              - 성공 시 `204 No Content`를 반환하며 응답 본문은 없습니다.
                              - 탈퇴 전에 갱신된 로그인 세션도 함께 종료합니다.

                              ### 실패 및 주의사항
                              - 다른 소셜 계정으로 인증하면 연결 해제와 자체 탈퇴를 모두 수행하지 않습니다.
                              - 소셜 연결 해제 실패 시 자체 회원 탈퇴를 진행하지 않습니다.
                              - 소셜 연결 해제 성공 후 자체 회원 탈퇴가 실패하면 외부 연결은 자동 복구되지 않습니다.
                              - 해당 부분 실패는 서버 로그를 통해 확인하고 운영상 재처리해야 합니다.
                              - 탈퇴 완료 후 기존 Access Token으로 다시 호출하면 인증 오류가 발생하며 중복 탈퇴는 처리하지 않습니다.
                              """,
      security = @SecurityRequirement(name = OpenApiConfig.BEARER_AUTH),
      requestBody =
          @RequestBody(
              required = true,
              description =
                  "LOCAL은 password만, GOOGLE·KAKAO는 authorizationCode와 redirectUri만 전달합니다.",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_VALUE,
                      schema = @Schema(implementation = MemberWithdrawalRequest.class),
                      examples = {
                        @ExampleObject(
                            name = "LOCAL 회원 탈퇴",
                            value =
                                """
                                                                        {
                                                                          "password": "CurrentPassword123!"
                                                                        }
                                                                        """),
                        @ExampleObject(
                            name = "KAKAO 회원 탈퇴",
                            value =
                                """
                                                                        {
                                                                          "authorizationCode": "kakao-authorization-code",
                                                                          "redirectUri": "http://localhost:3000/oauth/kakao/callback"
                                                                        }
                                                                        """),
                        @ExampleObject(
                            name = "GOOGLE 회원 탈퇴",
                            value =
                                """
                                                                        {
                                                                          "authorizationCode": "google-authorization-code",
                                                                          "redirectUri": "http://localhost:3000/oauth/google/callback"
                                                                        }
                                                                        """)
                      })))
  @ApiResponses({
    @ApiResponse(responseCode = "204", description = "회원 탈퇴 성공 (응답 본문 없음)", content = @Content),
    @ApiResponse(
        responseCode = "400",
        description = "탈퇴 인증 정보 누락 또는 요청 형식 오류",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "인증 정보 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"탈퇴 인증 정보는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "인증 정보 중복",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호와 소셜 인증 정보를 함께 전달할 수 없습니다.\"}"),
                  @ExampleObject(
                      name = "LOCAL 비밀번호 공백",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"현재 비밀번호는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "소셜 인가 코드 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"인가 코드는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "Redirect URI 누락",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"Redirect URI는 필수입니다.\"}"),
                  @ExampleObject(
                      name = "LOCAL 회원에게 소셜 인증 정보 전달",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"LOCAL 회원은 현재 비밀번호를 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "소셜 회원에게 비밀번호 전달",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"소셜 회원은 인가 코드와 Redirect URI를 전달해 주세요.\"}"),
                  @ExampleObject(
                      name = "비밀번호 최대 바이트 초과",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"비밀번호는 UTF-8 기준 72바이트 이하로 입력해 주세요.\"}"),
                  @ExampleObject(
                      name = "요청 본문 누락 또는 JSON 형식 오류",
                      value =
                          "{\"success\":false,\"code\":\"INVALID_REQUEST\",\"message\":\"요청값이 올바르지 않습니다.\"}")
                })),
    @ApiResponse(
        responseCode = "401",
        description = "로그인 세션 오류, 재인증 실패, 다른 계정 인증 또는 로그인 잠금",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "인증 필요",
                      value =
                          "{\"success\":false,\"code\":\"AUTHENTICATION_REQUIRED\",\"message\":\"인증이 필요합니다.\"}"),
                  @ExampleObject(
                      name = "LOCAL 비밀번호 오류",
                      value =
                          "{\"success\":false,\"code\":\"LOGIN_FAILED\",\"message\":\"이메일 또는 비밀번호가 올바르지 않습니다.\",\"failureCount\":1,\"maxFailureCount\":5}"),
                  @ExampleObject(
                      name = "LOCAL 로그인 잠금",
                      value =
                          "{\"success\":false,\"code\":\"LOGIN_LOCKED\",\"message\":\"로그인 시도 횟수를 초과했습니다. 비밀번호를 변경해주세요.\",\"failureCount\":5,\"maxFailureCount\":5}"),
                  @ExampleObject(
                      name = "Kakao 인증 실패",
                      value =
                          "{\"success\":false,\"code\":\"KAKAO_AUTHENTICATION_FAILED\",\"message\":\"Kakao 인증에 실패했습니다.\"}"),
                  @ExampleObject(
                      name = "Google 인증 실패",
                      value =
                          "{\"success\":false,\"code\":\"GOOGLE_AUTHENTICATION_FAILED\",\"message\":\"Google 인증에 실패했습니다.\"}"),
                  @ExampleObject(
                      name = "다른 계정 인증",
                      value =
                          "{\"success\":false,\"code\":\"WITHDRAWAL_ACCOUNT_MISMATCH\",\"message\":\"현재 로그인한 회원과 재인증한 계정이 일치하지 않습니다.\"}")
                })),
    @ApiResponse(
        responseCode = "404",
        description = "탈퇴 대상 회원이 존재하지 않거나 비활성 상태",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"MEMBER_NOT_FOUND\",\"message\":\"회원을 찾을 수 없습니다.\"}"))),
    @ApiResponse(
        responseCode = "415",
        description = "지원하지 않는 요청 Content-Type",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples =
                    @ExampleObject(
                        value =
                            "{\"success\":false,\"code\":\"UNSUPPORTED_MEDIA_TYPE\",\"message\":\"지원하지 않는 요청 형식입니다.\"}"))),
    @ApiResponse(
        responseCode = "500",
        description = "소셜 인증 서버 장애 또는 소셜 연결 해제 실패",
        content =
            @Content(
                mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = ErrorResponse.class),
                examples = {
                  @ExampleObject(
                      name = "Kakao 인증 서버 오류",
                      value =
                          "{\"success\":false,\"code\":\"KAKAO_AUTH_SERVER_ERROR\",\"message\":\"Kakao 인증 서버에 연결할 수 없습니다.\"}"),
                  @ExampleObject(
                      name = "Google 인증 서버 오류",
                      value =
                          "{\"success\":false,\"code\":\"GOOGLE_AUTH_SERVER_ERROR\",\"message\":\"Google 인증 서버에 연결할 수 없습니다.\"}"),
                  @ExampleObject(
                      name = "Kakao 연결 해제 실패",
                      value =
                          "{\"success\":false,\"code\":\"KAKAO_UNLINK_FAILED\",\"message\":\"카카오 계정 연결 해제에 실패했습니다. 잠시 후 다시 시도해 주세요.\"}"),
                  @ExampleObject(
                      name = "Google 권한 철회 실패",
                      value =
                          "{\"success\":false,\"code\":\"GOOGLE_REVOKE_FAILED\",\"message\":\"구글 계정 연결 해제에 실패했습니다. 잠시 후 다시 시도해 주세요.\"}")
                }))
  })
  ResponseEntity<Void> withdraw(
      MemberWithdrawalRequest request, @Parameter(hidden = true) Authentication authentication);
}
