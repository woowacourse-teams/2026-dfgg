package dfgg.recommendation.serving.config;

import dfgg.catalog.image.AssetProperties;
import dfgg.catalog.image.IconFolderProbe;
import dfgg.catalog.image.ImageUrls;
import dfgg.catalog.patch.LeagueOfLegendsVersionProperties;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.recommendation.serving.ServingIconVersion;
import dfgg.recommendation.serving.ServingPatch;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AssetProperties.class, LeagueOfLegendsVersionProperties.class})
public class AssetImageConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AssetImageConfiguration.class);
    private static final String MARKER_SPELL = "SummonerFlash";

    /**
     * 아이콘 폴더는 서빙 패치를 따른다. 새 패치 폴더는 nightly 파이프라인(sync-icons.sh)이 만들고,
     * 아직 없으면 이전 패치 폴더로 물러난다.
     */
    @Bean
    ServingIconVersion servingIconVersion(AssetProperties assets, ServingPatch servingPatch,
            RecentPatchWindowCache window, LeagueOfLegendsVersionProperties riot,
            @Value("${assets.icon-fallback.enabled:true}") boolean fallbackEnabled) {
        IconFolderProbe probe = new IconFolderProbe(Duration.ofSeconds(3));
        ServingIconVersion icons = new ServingIconVersion(
                version -> probe.check(assets.imageUrls(version).summonerSpellOf(MARKER_SPELL)),
                fallbackEnabled, riot.version());
        icons.initialize(servingPatch.current(), window.current().patches());
        log.info("아이콘 폴더 버전: serving={}, icons={}", servingPatch.current(), icons.current());
        return icons;
    }

    @Bean
    ImageUrls imageUrls(AssetProperties assets, ServingIconVersion icons) {
        return assets.imageUrls(icons::current);
    }
}
