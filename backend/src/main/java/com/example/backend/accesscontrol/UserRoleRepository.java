package com.example.backend.accesscontrol;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRoleRepository extends JpaRepository<UserRoleEntity, UUID> {

    List<UserRoleEntity> findByUserId(UUID userId);

    @Query("""
            SELECT COUNT(ur) FROM UserRoleEntity ur
            JOIN RoleEntity r ON ur.roleId = r.id
            JOIN UserEntity u ON ur.userId = u.id
            WHERE r.code = :roleCode
              AND u.status <> 'DISABLED'
            """)
    long countActiveUsersWithRole(@Param("roleCode") String roleCode);

    @Query("""
            SELECT COUNT(ur) > 0 FROM UserRoleEntity ur
            JOIN RoleEntity r ON ur.roleId = r.id
            WHERE ur.userId = :userId
              AND r.code = :roleCode
            """)
    boolean userHasRole(@Param("userId") UUID userId, @Param("roleCode") String roleCode);
}