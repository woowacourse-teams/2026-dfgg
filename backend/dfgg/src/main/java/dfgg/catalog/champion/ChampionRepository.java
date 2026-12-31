package dfgg.catalog.champion;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ChampionRepository extends JpaRepository<Champion, Long> {

    Optional<Champion> findByRiotKeyIgnoreCase(String riotKey);

    @Query(value = """
            SELECT champion.*
            FROM champions champion
            WHERE EXISTS (
                SELECT 1
                FROM jsonb_each_text(champion.name) AS localized_name(language, value)
                WHERE lower(localized_name.value) = lower(:name)
            )
            """, nativeQuery = true)
    Optional<Champion> findByNameIgnoreCase(@Param("name") String name);

    /**
     * 태그까지 함께 읽어온다. {@code championTags}는 {@code @ElementCollection}이라 기본이 지연
     * 로딩이고, 트랜잭션 밖에서 읽으면 {@code LazyInitializationException}이 난다.
     * <p>
     * feature 추출은 서빙(트랜잭션 안)과 평가 하네스·학습 데이터 export(트랜잭션 밖)에서
     * 모두 돌기 때문에, 호출자의 트랜잭션 여부에 기대지 않고 여기서 미리 채운다.
     */
    @Query("""
            SELECT DISTINCT champion
            FROM Champion champion
            LEFT JOIN FETCH champion.championTags
            WHERE champion.championId IN :championIds
            """)
    List<Champion> findAllWithTagsByChampionIdIn(@Param("championIds") Collection<Long> championIds);

    /**
     * 모든 챔피언을 태그까지 함께 읽어온다. 이름 색인은 읽은 챔피언을 트랜잭션이 끝난 뒤에도
     * 들고 있다가 여러 요청에 돌려주므로, 태그를 지금 채워 두지 않으면 나중에 읽을 때 실패한다.
     */
    @Query("""
            SELECT DISTINCT champion
            FROM Champion champion
            LEFT JOIN FETCH champion.championTags
            """)
    List<Champion> findAllWithTags();
}
