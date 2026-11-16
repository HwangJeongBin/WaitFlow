package com.waitflow.audit.repository;

import com.waitflow.audit.domain.AdminAuditLog;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AdminAuditLogRepository extends JpaRepository<AdminAuditLog, Long> {

    List<AdminAuditLog> findFirst50ByOrderByCreatedAtDescIdDesc();
}
