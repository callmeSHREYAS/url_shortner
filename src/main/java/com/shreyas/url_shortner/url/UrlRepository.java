package com.shreyas.url_shortner.url;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface UrlRepository extends JpaRepository<Url, Long> {
    boolean existsByShortCode(String shortCode);

    Optional<Url> findByShortCode(String shortCode);

    Optional<Url> findByShortCodeAndActiveTrue(String shortCode);

    Optional<Url> findByIdAndOwner_Id(Long id, Long ownerId);

    Optional<Url> findByIdAndOwner_IdAndActiveFalse(Long id, Long ownerId);

    Optional<Url> findByIdAndActiveFalse(Long id);

    Page<Url> findAllByOwner_IdAndActiveTrue(Long ownerId, Pageable pageable);

    Page<Url> findAllByOwner_IdAndActiveFalse(Long ownerId, Pageable pageable);

    Page<Url> findAllByActiveTrue(Pageable pageable);

    Page<Url> findAllByActiveFalse(Pageable pageable);
}
