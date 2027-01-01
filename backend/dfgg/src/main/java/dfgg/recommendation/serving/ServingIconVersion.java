package dfgg.recommendation.serving;

import dfgg.catalog.image.IconFolderProbe.Presence;
import dfgg.catalog.image.IconVersionResolver;
import java.util.Collection;
import java.util.function.Function;

/** 응답 이미지 주소에 넣는 아이콘 폴더 버전. 서빙 패치 폴더가 아직 없으면 이전 패치 폴더를 쓴다. */
public class ServingIconVersion {

    private final Function<String, Presence> probe;
    private final boolean fallbackEnabled;
    private final String configuredVersion;

    private volatile String current;

    public ServingIconVersion(Function<String, Presence> probe, boolean fallbackEnabled, String configuredVersion) {
        this.probe = probe;
        this.fallbackEnabled = fallbackEnabled;
        this.configuredVersion = configuredVersion;
    }

    public String current() {
        return current;
    }

    /** 기동 때 정한다. 폴더를 확인하지 못해도 기동을 막지 않고 서빙 패치 폴더를 쓴다. */
    public void initialize(String servingPatch, Collection<String> observedPatches) {
        current = resolve(probe, servingPatch, observedPatches);
    }

    /** 새 서빙 패치에 쓸 폴더를 고른다. 있는 폴더가 없으면 지금 폴더를 유지하고, 확인하지 못하면 예외를 던져 지금 폴더를 계속 쓰게 한다. */
    public String prepare(String servingPatch, Collection<String> observedPatches) {
        String chosen = resolve(this::knownPresenceOf, servingPatch, observedPatches);
        if (fallbackEnabled && knownPresenceOf(chosen) == Presence.MISSING) {
            return current;
        }
        return chosen;
    }

    public void replace(String version) {
        current = version;
    }

    /** 서빙 패치 폴더를 쓰고 있는가. 아니면 그 폴더가 생겼는지 다시 볼 필요가 있다. */
    public boolean follows(String servingPatch) {
        return !fallbackEnabled || servingPatch.equals(current);
    }

    private String resolve(Function<String, Presence> source, String servingPatch, Collection<String> observedPatches) {
        if (!fallbackEnabled) {
            return servingPatch;
        }
        return new IconVersionResolver(source).resolve(servingPatch, observedPatches, configuredVersion);
    }

    private Presence knownPresenceOf(String version) {
        Presence presence = probe.apply(version);
        if (presence == Presence.UNKNOWN) {
            throw new IllegalStateException("아이콘 폴더를 확인하지 못했습니다: " + version);
        }
        return presence;
    }
}
