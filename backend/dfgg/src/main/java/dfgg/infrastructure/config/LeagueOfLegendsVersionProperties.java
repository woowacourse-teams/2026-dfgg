package dfgg.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * DB에 관측된 패치가 없을 때 쓰는 기본 패치 버전(예: {@code 16.18}).
 * 운영 패치와 아이콘 폴더는 DB 최신 패치를 따르는 {@code ServingPatch}가 정한다.
 */
@ConfigurationProperties("riot")
public record LeagueOfLegendsVersionProperties(
        String version
) {
    public LeagueOfLegendsVersionProperties {
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("riot.version must not be blank");
        }
        version = version.strip();
    }
}
