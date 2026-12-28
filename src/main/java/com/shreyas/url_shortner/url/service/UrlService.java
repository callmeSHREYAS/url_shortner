package com.shreyas.url_shortner.url.service;


import org.springframework.stereotype.Service;
import com.shreyas.url_shortner.util.ShortCodeCodec;

@Service
public class UrlService {

    private final DatabaseIdAllocator idAllocator;
    private final ShortCodeCodec shortCodeCodec;

    public UrlService(DatabaseIdAllocator idAllocator, ShortCodeCodec shortCodeCodec) {
        this.idAllocator = idAllocator;
        this.shortCodeCodec = shortCodeCodec;
    }

    public String generateShortCode(String url) {
        return shortCodeCodec.encodeId(idAllocator.nextId());
    }
}
