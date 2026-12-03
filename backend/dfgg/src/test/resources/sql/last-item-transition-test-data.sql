-- 마지막 아이템 다음 구매 분포(findNextItemAfterLastItem) 검증용. 그레이브즈(104) JUNGLE, 최근 패치 = {16.17}
--
--   L1 16.17 승 6610,3071,3053        6610 다음 → 3071
--   L2 16.17 패 6610,3071             6610 다음 → 3071
--   L3 16.15 승 6610,3071,3053        6610 다음 → 3071 (옛 패치)
--   L4 16.15 승 6610,3053             6610 다음 → 3053 (옛 패치)
--   L5 16.17 승 3071,3157             3157은 언제나 맨 끝이라 다음 아이템이 없다
--   L6 16.17 승 6610,3053,6610,3071   6610이 두 번 나온다 → 처음 나온 자리 다음인 3053만 센다
--
-- 6610 다음: 3071 = 전체 3(승 2) / 최근 2(승 1), 3053 = 전체 2(승 2) / 최근 1(승 1)
DELETE FROM normalized_match_participants;

INSERT INTO normalized_match_participants (
    match_id, patch, queue_id, puuid, participant_id, champion_id, team_id, position, tier, win,
    final_core_item_ids, core_item_purchase_order, core_item_purchase_order_complete
) VALUES
    ('L1', '16.17', 420, 'l1', 1, 104, 100, 'JUNGLE', 'EMERALD', true,  '6610,3071,3053', '6610,3071,3053', true),
    ('L2', '16.17', 420, 'l2', 1, 104, 100, 'JUNGLE', 'EMERALD', false, '6610,3071', '6610,3071', true),
    ('L3', '16.15', 420, 'l3', 1, 104, 100, 'JUNGLE', 'EMERALD', true,  '6610,3071,3053', '6610,3071,3053', true),
    ('L4', '16.15', 420, 'l4', 1, 104, 100, 'JUNGLE', 'EMERALD', true,  '6610,3053', '6610,3053', true),
    ('L5', '16.17', 420, 'l5', 1, 104, 100, 'JUNGLE', 'EMERALD', true,  '3071,3157', '3071,3157', true),
    ('L6', '16.17', 420, 'l6', 1, 104, 100, 'JUNGLE', 'EMERALD', true,  '6610,3053,3071', '6610,3053,6610,3071', true);
