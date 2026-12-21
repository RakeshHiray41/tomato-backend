package com.tomato.tomato_backend.repository;

import com.tomato.tomato_backend.entity.DispatchJob;
import java.time.Instant;
import java.util.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface DispatchJobRepository extends JpaRepository<DispatchJob, UUID> {
    @Query(value = "select * from dispatch_job where run_at <= :now order by run_at limit 1 for update skip locked",
            nativeQuery = true)
    Optional<DispatchJob> lockNextDue(@Param("now") Instant now);
}