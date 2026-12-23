package com.shreyas.url_shortner.url;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import java.util.Optional;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.QueryHints;

public interface UrlRepository extends JpaRepository<Url, Long> {
    boolean existsByShortCode(String shortCode);

    Optional<Url> findByShortCode(String shortCode);

    @QueryHints(@QueryHint(name = "jakarta.persistence.query.timeout", value = "800"))
    Optional<Url> findByShortCodeAndDeletedAtIsNull(String shortCode);

    Optional<Url> findByIdAndOwner_Id(Long id, Long ownerId);

    Optional<Url> findByIdAndOwner_IdAndDeletedAtIsNotNull(Long id, Long ownerId);

    Optional<Url> findByIdAndDeletedAtIsNotNull(Long id);

    Page<Url> findAllByOwner_IdAndDeletedAtIsNull(Long ownerId, Pageable pageable);

    Page<Url> findAllByOwner_IdAndDeletedAtIsNotNull(Long ownerId, Pageable pageable);

    Page<Url> findAllByDeletedAtIsNull(Pageable pageable);

    Page<Url> findAllByDeletedAtIsNotNull(Pageable pageable);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(value = "UPDATE urls SET deleted_at = NOW(6) WHERE id = :id", nativeQuery = true)
    int softDeleteById(@Param("id") Long id);

    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM urls
            WHERE deleted_at IS NOT NULL
              AND deleted_at < DATE_SUB(NOW(6), INTERVAL :retentionSeconds SECOND)
            LIMIT 1000
            """, nativeQuery = true)
    int purgeDeletedBeforeRetention(@Param("retentionSeconds") int retentionSeconds);
}
