package dfgg.matchdata.collection;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface RawMatchRepository extends JpaRepository<RawMatch, String> {

    /** 구매 적재 대상은 참가자 정규화 여부와 관계없이 Raw Match와 Timeline이 모두 있는 경기다. */
    @Query("""
            SELECT rawMatch.matchId
            FROM RawMatch rawMatch
            WHERE EXISTS (
                  SELECT timeline.matchId
                  FROM RawMatchTimeline timeline
                  WHERE timeline.matchId = rawMatch.matchId
              )
            ORDER BY rawMatch.matchId
            """)
    List<String> findMatchIdsWithTimeline();

    /** 구매 적재 대상 중 참가자 정규화로 패치가 확인된 경기만 커서 이후부터 고른다. */
    @Query("""
            SELECT rawMatch.matchId
            FROM RawMatch rawMatch
            WHERE rawMatch.matchId > :cursor
              AND EXISTS (
                  SELECT timeline.matchId
                  FROM RawMatchTimeline timeline
                  WHERE timeline.matchId = rawMatch.matchId
              )
              AND EXISTS (
                  SELECT participant.matchId
                  FROM NormalizedMatchParticipant participant
                  WHERE participant.matchId = rawMatch.matchId
                    AND participant.patch = :patch
              )
            ORDER BY rawMatch.matchId
            """)
    List<String> findMatchIdsWithTimelineForPatchAfter(
            @Param("cursor") String cursor,
            @Param("patch") String patch,
            Pageable pageable
    );

    /** 룬 적재 대상 중 참가자 정규화로 패치가 확인된 경기만 커서 이후부터 고른다. 룬은 Timeline이 필요 없다. */
    @Query("""
            SELECT rawMatch.matchId
            FROM RawMatch rawMatch
            WHERE rawMatch.matchId > :cursor
              AND EXISTS (
                  SELECT participant.matchId
                  FROM NormalizedMatchParticipant participant
                  WHERE participant.matchId = rawMatch.matchId
                    AND participant.patch = :patch
              )
            ORDER BY rawMatch.matchId
            """)
    List<String> findMatchIdsForPatchAfter(
            @Param("cursor") String cursor,
            @Param("patch") String patch,
            Pageable pageable
    );

    @Query("""
            SELECT rawMatch.matchId
            FROM RawMatch rawMatch
            WHERE rawMatch.matchId > :cursor
              AND NOT EXISTS (
                  SELECT timeline.matchId
                  FROM RawMatchTimeline timeline
                  WHERE timeline.matchId = rawMatch.matchId
              )
            ORDER BY rawMatch.matchId
            """)
    List<String> findMatchIdsMissingTimelineAfter(
            @Param("cursor") String cursor,
            Pageable pageable
    );

    /**
     * 원본은 모두 있지만 참가자를 정규화하지 않은 경기를 커서 이후부터 고른다.
     * 처리를 기다리거나 재시도할 이벤트가 남은 경기는 빼서, 수집할 때의 티어를 다른 티어로 덮어쓰지 않는다.
     */
    @Query(value = """
            SELECT raw_match.match_id
            FROM raw_matches raw_match
            WHERE raw_match.match_id > :cursor
              AND EXISTS (
                  SELECT 1 FROM raw_match_timelines timeline WHERE timeline.match_id = raw_match.match_id
              )
              AND (
                  NOT EXISTS (
                      SELECT 1 FROM normalized_match_participants participant
                      WHERE participant.match_id = raw_match.match_id
                  )
                  OR EXISTS (
                      SELECT 1 FROM normalized_match_participants legacy
                      WHERE legacy.match_id = raw_match.match_id
                        AND (legacy.tier IS NULL OR legacy.tier = '')
                  )
              )
              AND NOT EXISTS (
                  SELECT 1 FROM event_publication publication
                  WHERE publication.event_type = :eventType
                    AND CAST(publication.serialized_event AS jsonb) ->> 'matchId' = raw_match.match_id
              )
            ORDER BY raw_match.match_id
            """, nativeQuery = true)
    List<String> findMatchIdsReadyForNormalizationAfter(
            @Param("cursor") String cursor,
            @Param("eventType") String eventType,
            Pageable pageable
    );

    /**
     * <b>이미 정규화된</b> 매치를 재정규화 대상으로 고른다.
     * {@link #findMatchIdsReadyForNormalizationAfter}와 정확히 반대 조건이다 — 그쪽은 아직
     * 정규화되지 않은 매치를 찾고, 이쪽은 이미 된 매치를 다시 돌리기 위해 찾는다.
     *
     * <p>정규화 로직(예: {@code CoreItemPurchaseOrderCalculator})을 고쳤을 때 기존 데이터에
     * 반영하는 유일한 경로다. 정규화 결과는 한 번 저장되면 스스로 갱신되지 않는다.
     *
     * <p>Timeline이 없는 매치는 제외한다 — 원본이 불완전하면 다시 돌려도 같은 결과다.
     * 티어로 거르는 이유는 replay가 티어별로 참가자를 찾기 때문이다.
     */
    @Query("""
            SELECT rawMatch.matchId
            FROM RawMatch rawMatch
            WHERE rawMatch.matchId > :cursor
              AND EXISTS (
                  SELECT timeline.matchId
                  FROM RawMatchTimeline timeline
                  WHERE timeline.matchId = rawMatch.matchId
              )
              AND EXISTS (
                  SELECT participant.matchId
                  FROM NormalizedMatchParticipant participant
                  WHERE participant.matchId = rawMatch.matchId
                    AND participant.tier = :tier
              )
            ORDER BY rawMatch.matchId
            """)
    List<String> findNormalizedMatchIdsForRenormalizationAfter(
            @Param("cursor") String cursor,
            @Param("tier") String tier,
            Pageable pageable
    );

    @Query("""
            SELECT rawMatch.matchId
            FROM RawMatch rawMatch
            WHERE rawMatch.matchId IN :matchIds
            """)
    Set<String> findExistingMatchIds(@Param("matchIds") Collection<String> matchIds);

    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO raw_matches (match_id, raw_data)
            VALUES (:matchId, :rawData)
            ON CONFLICT (match_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("matchId") String matchId,
            @Param("rawData") String rawData
    );
}
