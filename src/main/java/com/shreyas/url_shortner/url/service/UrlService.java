package com.shreyas.url_shortner.url.service;


import org.springframework.stereotype.Service;

import com.shreyas.url_shortner.util.ShortCodeCodec;

@Service
public class UrlService {

    private final ZooKeeperService zooKeeperService;
    private final ShortCodeCodec shortCodeCodec;

    public UrlService(ZooKeeperService zooKeeperService, ShortCodeCodec shortCodeCodec) {
        this.zooKeeperService = zooKeeperService;
        this.shortCodeCodec = shortCodeCodec;
    }

    public String generateShortCode(String url) {

        long id;
        try {
            id = zooKeeperService.getNextCounter();
        } catch (Exception e) {
            throw new RuntimeException("Failed to get counter from ZooKeeper", e);
        }

        return shortCodeCodec.encodeId(id);
    }
}
