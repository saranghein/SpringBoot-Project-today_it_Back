package com.todayit.member.repository;

import com.todayit.member.entity.MemberRole;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 회원 권한 정보를 조회하고 저장하는 JPA Repository이다. */
public interface MemberRoleRepository extends JpaRepository<MemberRole, Integer> {

  /**
   * 권한 이름으로 권한 식별자를 조회한다.
   *
   * @param roleName 조회할 권한 이름
   * @return 권한 식별자
   */
  @Query(
      value =
          """
                    SELECT roles_id
                    FROM roles
                    WHERE name = :roleName
                      AND deleted_at IS NULL
                    """,
      nativeQuery = true)
  Optional<Integer> findRoleIdByName(@Param("roleName") String roleName);

  /**
   * 탈퇴 회원에게 부여된 모든 권한을 제거한다.
   *
   * @param memberId 탈퇴할 회원 식별자
   * @return 삭제된 회원 권한 수
   */
  @Modifying
  @Query(
      """
          DELETE FROM MemberRole mr
          WHERE mr.memberId = :memberId
          """)
  int deleteByMemberId(@Param("memberId") String memberId);
}
