package com.example.vod.service;

import com.example.vod.caller.CallerContext;
import com.example.vod.common.domain.media.Media;
import com.example.vod.common.domain.media.MediaMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * 按调用方隔离媒资：internal 请求只能看见自己 appId 下的 fileId。
 * 公开 debug 面不强制归属，便于本地演示页。
 */
@Component
public class MediaAccessGuard {

    private final MediaMapper mediaMapper;

    public MediaAccessGuard(MediaMapper mediaMapper) {
        this.mediaMapper = mediaMapper;
    }

    public Media requireVisible(String fileId) {
        Media media = mediaMapper.findByFileId(fileId);
        if (media == null || !visible(media)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "media not found: " + fileId);
        }
        return media;
    }

    public boolean visible(Media media) {
        if (!CallerContext.enforceOwnership()) {
            return true;
        }
        String owner = media.getAppId() == null || media.getAppId().isBlank()
                ? CallerContext.APP_DEFAULT
                : media.getAppId();
        return owner.equals(CallerContext.currentAppId());
    }
}
