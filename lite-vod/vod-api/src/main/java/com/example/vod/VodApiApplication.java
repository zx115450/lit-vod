package com.example.vod;

import com.example.vod.common.config.AbrProperties;
import com.example.vod.common.config.PreviewProperties;
import com.example.vod.config.InternalProperties;
import com.example.vod.config.LifecycleProperties;
import com.example.vod.config.PlaySignProperties;
import com.example.vod.config.UploadProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * vod-api 主类。
 *
 * <p>不显式加 @MapperScan：MyBatis Spring Boot Starter 的自动扫描会以
 * @SpringBootApplication 所在包（com.example.vod）为基包递归扫描 @Mapper 接口，
 * com.example.vod.common.domain.media 在其子包下，会被自动注册。
 * 显式 @MapperScan 反而会破坏 @WebMvcTest 这类切片测试
 * （切片上下文没有 DataSource / SqlSessionFactory，mapper bean 会初始化失败）。
 */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties({
        PlaySignProperties.class,
        UploadProperties.class,
        AbrProperties.class,
        PreviewProperties.class,
        InternalProperties.class,
        LifecycleProperties.class
})
public class VodApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(VodApiApplication.class, args);
    }
}
