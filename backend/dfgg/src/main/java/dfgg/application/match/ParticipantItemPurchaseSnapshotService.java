package dfgg.application.match;

import dfgg.application.match.ParticipantItemPurchaseSnapshot.Reason;
import dfgg.application.match.ParticipantItemPurchaseSnapshot.Status;
import dfgg.domain.match.NormalizedMatchParticipantItemEvent;
import dfgg.domain.match.NormalizedMatchParticipantItemEventRepository;
import dfgg.domain.match.ParticipantItemEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 정규화된 구매 행, 아이템 Fact, 구매 직전 Inventory와 Gold Range를 연결한다. */
@Service
public class ParticipantItemPurchaseSnapshotService {

    private final NormalizedMatchParticipantItemEventRepository eventRepository;
    private final PurchaseInventoryReconstructor inventoryReconstructor;
    private final PurchaseMaterialLinker materialLinker;

    public ParticipantItemPurchaseSnapshotService(
            NormalizedMatchParticipantItemEventRepository eventRepository,
            PurchaseInventoryReconstructor inventoryReconstructor,
            PurchaseMaterialLinker materialLinker
    ) {
        this.eventRepository = eventRepository;
        this.inventoryReconstructor = inventoryReconstructor;
        this.materialLinker = materialLinker;
    }

    /** 저장된 한 경기의 구매와 아이템 Fact를 연결해 원천 순번대로 반환한다. Raw JSON을 다시 읽지 않는다. */
    @Transactional(readOnly = true)
    public List<ParticipantItemPurchaseSnapshot> snapshotsForMatch(String matchId) {
        return snapshots(loadEvents(matchId));
    }

    /** 초기 정책: 아이템 이벤트 간 10초 공백으로 묶고 30초 초과 묶음은 사용하지 않는다. */
    @Transactional(readOnly = true)
    public List<ParticipantItemPurchaseBundle> bundlesForMatch(String matchId) {
        return prepareForMatch(matchId).bundles();
    }

    public PreparedPurchases prepareForMatch(String matchId) {
        var normalizedEvents = loadEvents(matchId);
        var purchaseSnapshots = snapshots(normalizedEvents);
        if (normalizedEvents.stream().anyMatch(event -> !event.hasReplaySource())) {
            throw new IllegalStateException("구매 묶음 추출 전에 전체 아이템 이벤트 재정규화가 필요합니다.");
        }
        Map<ParticipantItemEvent, ParticipantItemPurchaseSnapshot> snapshotsBySource = new HashMap<>();
        for (var snapshot : purchaseSnapshots) {
            snapshotsBySource.put(snapshot.sourceEvent(), snapshot);
        }
        Map<Integer, List<ParticipantItemEvent>> byParticipant = new LinkedHashMap<>();
        for (var event : normalizedEvents) {
            byParticipant.computeIfAbsent(event.getParticipantId(), ignored -> new ArrayList<>())
                    .add(event.toParticipantItemEvent());
        }
        List<ParticipantItemPurchaseBundle> bundles = new ArrayList<>();
        for (var events : byParticipant.values()) {
            List<ParticipantItemEvent> segment = new ArrayList<>();
            for (var event : events) {
                if (!segment.isEmpty() && separatedByGap(segment.getLast(), event)) {
                    appendBundle(segment, events, snapshotsBySource, bundles);
                    segment.clear();
                }
                segment.add(event);
            }
            appendBundle(segment, events, snapshotsBySource, bundles);
        }
        return new PreparedPurchases(purchaseSnapshots, List.copyOf(bundles));
    }

    public record PreparedPurchases(List<ParticipantItemPurchaseSnapshot> snapshots,
                             List<ParticipantItemPurchaseBundle> bundles) {}

    private boolean separatedByGap(ParticipantItemEvent previous, ParticipantItemEvent current) {
        return previous.gameTimeMs() != null && current.gameTimeMs() != null
                && current.gameTimeMs() - previous.gameTimeMs() >= ParticipantItemPurchaseBundle.EVENT_GAP_MS;
    }

    private void appendBundle(List<ParticipantItemEvent> segment, List<ParticipantItemEvent> participantEvents,
            Map<ParticipantItemEvent, ParticipantItemPurchaseSnapshot> snapshotsBySource,
            List<ParticipantItemPurchaseBundle> bundles) {
        var purchases = segment.stream().filter(event -> "ITEM_PURCHASED".equals(event.eventType()))
                .map(snapshotsBySource::get).toList();
        if (!purchases.isEmpty()) {
            bundles.add(ParticipantItemPurchaseBundle.from(segment, purchases, participantEvents, materialLinker));
        }
    }

    private List<NormalizedMatchParticipantItemEvent> loadEvents(String matchId) {
        if (matchId == null || matchId.isBlank()) {
            throw new IllegalArgumentException("경기 ID(matchId)가 필요합니다.");
        }
        return eventRepository.findByMatchIdOrderByParticipantIdAscEventOrderAsc(matchId);
    }

    private List<ParticipantItemPurchaseSnapshot> snapshots(List<NormalizedMatchParticipantItemEvent> normalizedEvents) {
        boolean replaySourceMissing = normalizedEvents.stream().anyMatch(event -> !event.hasReplaySource());
        List<ParticipantItemEvent> events = replayEvents(normalizedEvents, replaySourceMissing);
        var positions = new dfgg.catalog.champion.ChampionPositionNormalizer();
        var supports = normalizedEvents.stream()
                .filter(event -> positions.normalize(event.getPosition())
                        .filter(dfgg.catalog.champion.ChampionPosition.SUPPORT::equals).isPresent())
                .map(NormalizedMatchParticipantItemEvent::getParticipantId)
                .collect(java.util.stream.Collectors.toSet());
        Map<ParticipantItemEvent, PurchaseInventoryReconstructor.PurchaseState> inventoryStates =
                inventoryReconstructor.reconstruct(events, patchOf(normalizedEvents), supports);
        List<ParticipantItemPurchaseSnapshot> snapshots = new ArrayList<>();
        for (NormalizedMatchParticipantItemEvent event : normalizedEvents) {
            if (event.isPurchase()) {
                snapshots.add(snapshot(event, replaySourceMissing, inventoryStates));
            }
        }
        return List.copyOf(snapshots);
    }

    private ParticipantItemPurchaseSnapshot snapshot(
            NormalizedMatchParticipantItemEvent purchase, boolean replaySourceMissing,
            Map<ParticipantItemEvent, PurchaseInventoryReconstructor.PurchaseState> inventoryStates) {
        if (replaySourceMissing) {
            return result(purchase, null, null, Status.UNRESOLVED, Reason.SOURCE_EVENT_MISSING);
        }
        ParticipantItemEvent sourceEvent = purchase.toParticipantItemEvent();
        if (!purchase.getPurchaseType().isComponentRecommendationTarget()) {
            return result(purchase, sourceEvent, null, Status.EXCLUDED, Reason.OUT_OF_RECOMMENDATION_SCOPE);
        }

        PurchaseInventoryReconstructor.PurchaseState state = inventoryStates.get(sourceEvent);
        if (state == null) {
            return result(purchase, sourceEvent, null, Status.UNRESOLVED, Reason.INVENTORY_UNRESOLVED);
        }
        if (state.cancellationUnresolved()) {
            return result(purchase, sourceEvent, state.inventoryBefore(), Status.UNRESOLVED,
                    Reason.CANCELLATION_UNRESOLVED);
        }
        if (state.purchaseUndone()) {
            return result(purchase, sourceEvent, state.inventoryBefore(), Status.EXCLUDED, Reason.PURCHASE_UNDONE);
        }
        if (state.inventoryBefore() == null || state.inventoryFailure() != null) {
            return result(purchase, sourceEvent, null, Status.UNRESOLVED, unresolvedReason(state));
        }
        if (purchase.getGoldLower() == null && purchase.getGoldUpper() == null) {
            return result(purchase, sourceEvent, state.inventoryBefore(), Status.EXCLUDED, Reason.GOLD_RANGE_MISSING);
        }
        if (!validGoldRange(purchase)) {
            return result(purchase, sourceEvent, state.inventoryBefore(), Status.UNRESOLVED,
                    Reason.GOLD_RANGE_INVALID);
        }
        return result(purchase, sourceEvent, state.inventoryBefore(), Status.READY, null);
    }

    private boolean validGoldRange(NormalizedMatchParticipantItemEvent purchase) {
        Integer lower = purchase.getGoldLower();
        Integer upper = purchase.getGoldUpper();
        return lower != null && upper != null && lower >= 0 && upper >= lower;
    }

    /** 원천 좌표가 없는 행이 하나라도 있으면 매치 전체를 재생하지 않는다. */
    private static List<ParticipantItemEvent> replayEvents(
            List<NormalizedMatchParticipantItemEvent> normalizedEvents,
            boolean replaySourceMissing
    ) {
        if (replaySourceMissing) {
            return List.of();
        }
        return normalizedEvents.stream()
                .map(NormalizedMatchParticipantItemEvent::toParticipantItemEvent)
                .toList();
    }

    private static String patchOf(List<NormalizedMatchParticipantItemEvent> normalizedEvents) {
        if (normalizedEvents.isEmpty()) {
            return null;
        }
        return normalizedEvents.getFirst().getPatch();
    }

    private static Reason unresolvedReason(PurchaseInventoryReconstructor.PurchaseState state) {
        if (state.inventoryFailure() == null) {
            return Reason.INVENTORY_UNRESOLVED;
        }
        return switch (state.inventoryFailure()) {
            case TRANSFORM_OUTPUT_UNOBSERVED -> Reason.TRANSFORM_OUTPUT_UNOBSERVED;
            default -> Reason.INVENTORY_UNRESOLVED;
        };
    }

    private ParticipantItemPurchaseSnapshot result(NormalizedMatchParticipantItemEvent purchase,
                                                   ParticipantItemEvent sourceEvent,
                                                   dfgg.catalog.item.ItemInventory inventoryBefore,
                                                   Status status, Reason reason) {
        return new ParticipantItemPurchaseSnapshot(purchase, sourceEvent, inventoryBefore, status, reason);
    }
}
