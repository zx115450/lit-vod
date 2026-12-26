package com.example.vod.service;

import com.example.vod.common.domain.media.MediaMapper;
import com.example.vod.config.InternalProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

final class TestFixtures {

    private TestFixtures() {
    }

    static VodMetrics metrics() {
        return new VodMetrics(new SimpleMeterRegistry());
    }

    static MediaAccessGuard guard(MediaMapper mapper) {
        return new MediaAccessGuard(mapper);
    }

    static QuotaService quota(MediaMapper mapper) {
        return new QuotaService(new InternalProperties(), mapper, metrics());
    }
}
