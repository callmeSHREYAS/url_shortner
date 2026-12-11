package com.shreyas.url_shortner.url;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Column;
import jakarta.persistence.Index;

@Entity
@Table(name = "urls", indexes = {
    // A unique index makes short-code redirects fast and prevents duplicate codes.
    @Index(name = "uk_urls_short_code", columnList = "short_code", unique = true)
})
public class Url {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;
    private String url;
    @Column(
        name = "short_code",
        nullable = false,
        columnDefinition = "varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs"
    )
    private String shortCode;

    public Url() {
    }

    public String getShortCode() {
        return shortCode;
    }

    public void setShortCode(String shortCode) {
        this.shortCode = shortCode;
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public String getUrl() {
        return url;
    }

    public void setName(String name) {
        this.name = name;
    }

    public void setUrl(String url) {
        this.url = url;
    }

}
