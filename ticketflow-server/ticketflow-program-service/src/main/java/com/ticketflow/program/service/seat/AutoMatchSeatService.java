package com.ticketflow.program.service.seat;

import cn.hutool.core.collection.CollectionUtil;
import com.ticketflow.contract.vo.SeatVo;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 自动配座的纯内存候选匹配。
 * <p>
 * 排内列表必须按列号升序；并发抢占后的剔除由调用方完成，本类不做 Redis/DB 操作。
 */
@Service
public class AutoMatchSeatService {

    /**
     * 在按排分组的座位中寻找列号连续的一段（长度 {@code seatCount}）。
     * <p>
     * 排内列表必须已按 colCode 升序；找到第一段连续座位即返回其副本，找不到返回空列表。
     *
     * @param rowSeatMap 排标识 → 该排座位列表
     * @param seatCount  需要的连座数量
     * @return 匹配到的座位（新列表）；无匹配返回空列表
     */
    public List<SeatVo> matchAdjacentSeatsInRowMap(Map<String, List<SeatVo>> rowSeatMap, int seatCount) {
        if (CollectionUtil.isEmpty(rowSeatMap)) {
            return new ArrayList<>();
        }
        for (Map.Entry<String, List<SeatVo>> entry : rowSeatMap.entrySet()) {
            List<SeatVo> rowList = entry.getValue();
            if (CollectionUtil.isEmpty(rowList) || rowList.size() < seatCount) {
                continue;
            }
            for (int i = 0; i <= rowList.size() - seatCount; i++) {
                boolean adjacent = true;
                for (int j = 0; j < seatCount - 1; j++) {
                    if (rowList.get(i + j + 1).getColCode() - rowList.get(i + j).getColCode() != 1) {
                        adjacent = false;
                        break;
                    }
                }
                if (adjacent) {
                    return new ArrayList<>(rowList.subList(i, i + seatCount));
                }
            }
        }
        return new ArrayList<>();
    }
}
