package com.example.vod.controller;

import com.example.vod.common.storage.MinioStorage;
import com.example.vod.gateway.PlayPathSupport;
import com.example.vod.service.PlayAuthService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;

/**
 * Nginx 回源：验签通过后签发内网 MinIO 短链，由网关带签名去拉私有桶。
 *
 * <p>浏览器只打 Nginx；桶不再对 {@code hls/} 匿名开放。
 */
@RestController
@RequestMapping("/internal")
public class InternalHlsOriginController {

    private static final Duration ORIGIN_TTL = Duration.ofSeconds(30);

    private final PlayAuthService playAuthService;
    private final MinioStorage minioStorage;

    public InternalHlsOriginController(PlayAuthService playAuthService, MinioStorage minioStorage) {
        this.playAuthService = playAuthService;
        this.minioStorage = minioStorage;
    }

    @GetMapping("/hls-origin")
    public ResponseEntity<Void> hlsOrigin(
            @RequestHeader(value = "X-Original-URI", required = false) String originalUri) {
        if (!playAuthService.authorizeOriginalUri(originalUri)) {
            return ResponseEntity.status(403).build();
        }
        Optional<PlayPathSupport.HlsRequest> parsed = PlayPathSupport.parse(originalUri);
        if (parsed.isEmpty()) {
            return ResponseEntity.status(403).build();
        }
        String signed = minioStorage.presignedGetInternal(parsed.get().objectKey(), ORIGIN_TTL);
        String originUri = toOriginUri(signed);
        if (originUri == null) {
            return ResponseEntity.status(502).build();
        }
        return ResponseEntity.ok()
                .header("X-Origin-URI", originUri)
                .build();
    }

    static String toOriginUri(String signedUrl) {
        try {
            URI uri = URI.create(signedUrl);
            String path = uri.getRawPath();
            if (path == null || path.isBlank()) {
                return null;
            }
            String query = uri.getRawQuery();
            return query == null || query.isBlank() ? path : path + "?" + query;
        } catch (Exception e) {
            return null;
        }
    }
}
