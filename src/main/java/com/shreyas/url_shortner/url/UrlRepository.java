package com.shreyas.url_shortner.url;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface UrlRepository extends JpaRepository<Url, Long> {
    // Custom query to find a URL by its short code
    Optional<Url> findByShortCode(String shortCode);
}
