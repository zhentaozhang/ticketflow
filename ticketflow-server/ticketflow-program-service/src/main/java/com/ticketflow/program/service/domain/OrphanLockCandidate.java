package com.ticketflow.program.service.domain;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 孤儿锁座候选：PROGRAM_RECORD 里的一条「下单流水」。
 * <p>
 * 它描述的是「Lua 已经把座位锁定 + 余票扣减 + 限购累加做完了」这件事，
 * 而不是「订单已经建好了」。两者之间还有一个发 Kafka 的动作，进程在那一步被 kill
 * 就会出现「座位锁着、没有订单、没有任何补偿记录」的孤儿状态。
 * <p>
 * 解析刻意只取回滚真正需要的字段（票档 + 座位），不做完整 domain 映射：
 * 这段 JSON 由 program-service 自己的 Lua 写出，形状是稳定的，没必要为它维护一份镜像实体。
 */
@Data
public class OrphanLockCandidate {

    /** PROGRAM_RECORD 的 field（记录类型_identifierId_userId）。 */
    private String identifierId;

    /** 下单流水里写入的订单号；旧格式流水没有该字段，为 null。 */
    private Long orderNumber;

    /** 下单流水里写入的用户 id；旧格式流水没有该字段，为 null。 */
    private Long userId;

    /** 流水时间戳（Redis 服务端时间，毫秒）。 */
    private Long timestamp;

    /** 归属该流水的节目 id。 */
    private Long programId;

    /** 票档 → 座位 id 列表。回滚时直接使用，不需要再读一次 Redis。 */
    private List<TicketCategorySeats> ticketCategorySeats = new ArrayList<>();

    /**
     * 是否具备回收所需的全部字段。
     * <p>
     * 缺 orderNumber 或 userId 的旧格式流水既无法确认订单是否已建，也无法走 user_id 索引点查，
     * 一律不动——宁可留一条锁座，也不能误释放别人正在用的座位。
     */
    public boolean isReclaimable() {
        return orderNumber != null && userId != null && timestamp != null
                && !ticketCategorySeats.isEmpty();
    }

    /**
     * 从 PROGRAM_RECORD 的 value（JSON 字符串）解析。
     *
     * @param programId    节目 id
     * @param identifierId 记录的 field
     * @param json         value
     * @return 候选；JSON 不合法时返回 null（跳过该条，不影响同批次其它记录）
     */
    public static OrphanLockCandidate parse(Long programId, String identifierId, String json) {
        JSONObject root;
        try {
            root = JSON.parseObject(json);
        } catch (Exception e) {
            return null;
        }
        if (root == null) {
            return null;
        }
        OrphanLockCandidate candidate = new OrphanLockCandidate();
        candidate.setProgramId(programId);
        candidate.setIdentifierId(identifierId);
        candidate.setTimestamp(root.getLong("timestamp"));
        candidate.setOrderNumber(root.getLong("orderNumber"));
        candidate.setUserId(root.getLong("userId"));

        JSONArray ticketCategoryRecords = root.getJSONArray("ticketCategoryRecordList");
        if (ticketCategoryRecords == null) {
            return candidate;
        }
        for (int i = 0; i < ticketCategoryRecords.size(); i++) {
            JSONObject categoryRecord = ticketCategoryRecords.getJSONObject(i);
            if (categoryRecord == null) {
                continue;
            }
            TicketCategorySeats seats = new TicketCategorySeats();
            seats.setTicketCategoryId(categoryRecord.getLong("ticketCategoryId"));
            JSONArray seatRecords = categoryRecord.getJSONArray("seatRecordList");
            if (seatRecords != null) {
                for (int j = 0; j < seatRecords.size(); j++) {
                    JSONObject seatRecord = seatRecords.getJSONObject(j);
                    if (seatRecord != null && seatRecord.getLong("seatId") != null) {
                        seats.getSeatIds().add(seatRecord.getLong("seatId"));
                    }
                }
            }
            if (seats.getTicketCategoryId() != null && !seats.getSeatIds().isEmpty()) {
                candidate.getTicketCategorySeats().add(seats);
            }
        }
        return candidate;
    }

    /**
     * 单个票档下的座位集合。
     */
    @Data
    public static class TicketCategorySeats {

        private Long ticketCategoryId;

        private List<Long> seatIds = new ArrayList<>();
    }
}
