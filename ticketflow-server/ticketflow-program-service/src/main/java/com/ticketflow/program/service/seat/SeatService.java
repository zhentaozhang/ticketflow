package com.ticketflow.program.service.seat;

import com.ticketflow.program.service.program.ShowTimeService;
import com.ticketflow.program.service.program.TicketCategoryService;

import cn.hutool.core.collection.CollectionUtil;
import com.ticketflow.program.cache.local.LocalCacheSeatTopology;
import com.ticketflow.constant.RedisKeyManage;
import com.ticketflow.program.dto.SeatListDto;
import com.ticketflow.program.entity.ProgramShowTime;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.BusinessStatus;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.program.seat.SeatLayoutTopology;
import com.ticketflow.program.enums.SeatType;
import com.ticketflow.program.util.CacheTtlUtil;
import com.ticketflow.program.vo.ProgramVo;
import com.ticketflow.program.vo.SeatRelateInfoVo;
import com.ticketflow.contract.vo.SeatVo;
import com.ticketflow.contract.vo.TicketCategoryVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 座位管理与选座查询。
 * <p>
 * 座位元数据复用进程内静态拓扑（{@link LocalCacheSeatTopology}），座位售卖状态以 Bitset 位图
 * （avail_bm / sold_bm）为权威。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeatService {

    private final RedisCache redisCache;
    private final LocalCacheSeatTopology localCacheSeatTopology;
    private final ShowTimeService showTimeService;
    private final TicketCategoryService ticketCategoryService;

    /**
     * 查询某票档全部座位：拓扑元数据 + 位图权威状态，按排/列排序返回。
     */
    public List<SeatVo> listSeat(Long programId, Long ticketCategoryId, Long expireTime, TimeUnit timeUnit) {
        return buildSeatList(programId, ticketCategoryId, null);
    }

    /**
     * 按排读取座位（选座页可视区域），构造阶段直接按排过滤。
     */
    public List<SeatVo> listSeatByRows(Long programId, Long ticketCategoryId, List<Integer> rowCodes,
                                       Long expireTime, TimeUnit timeUnit) {
        if (CollectionUtil.isEmpty(rowCodes)) {
            return buildSeatList(programId, ticketCategoryId, null);
        }
        Set<Integer> wanted = rowCodes.stream().filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        if (wanted.isEmpty()) {
            return new ArrayList<>();
        }
        return buildSeatList(programId, ticketCategoryId, wanted);
    }

    private List<SeatVo> buildSeatList(Long programId, Long ticketCategoryId, Set<Integer> rowFilter) {
        SeatLayoutTopology topology;
        try {
            topology = localCacheSeatTopology.getOrLoad(programId, ticketCategoryId);
        } catch (Exception e) {
            log.warn("加载座位拓扑失败 programId : {} categoryId : {}", programId, ticketCategoryId, e);
            return new ArrayList<>();
        }
        if (topology == null || topology.size() == 0) {
            return new ArrayList<>();
        }
        byte[] avail = redisCache.getBytes(RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, programId, ticketCategoryId));
        byte[] sold = null;
        if (avail != null && avail.length > 0) {
            sold = redisCache.getBytes(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, programId, ticketCategoryId));
        }
        int size = topology.size();
        List<SeatVo> seatVoList = new ArrayList<>(rowFilter == null ? size : Math.min(size, 64));
        for (int denseIdx = 0; denseIdx < size; denseIdx++) {
            int rowCode = topology.getRowCode(denseIdx);
            if (rowFilter != null && !rowFilter.contains(rowCode)) {
                continue;
            }
            int seatType = topology.getSeatType(denseIdx);
            SeatVo seatVo = new SeatVo();
            seatVo.setId(topology.getSeatId(denseIdx));
            seatVo.setProgramId(programId);
            seatVo.setTicketCategoryId(ticketCategoryId);
            seatVo.setRowCode(rowCode);
            seatVo.setColCode(topology.getColCode(denseIdx));
            seatVo.setSeatType(seatType);
            seatVo.setSeatTypeName(SeatType.getMsg(seatType));
            seatVo.setPrice(BigDecimal.valueOf(topology.getPriceCents(denseIdx)).movePointLeft(2));
            seatVo.setSellStatus(resolveSellStatus(avail, sold, denseIdx, topology));
            seatVoList.add(seatVo);
        }
        return seatVoList;
    }

    private Integer resolveSellStatus(byte[] avail, byte[] sold, int denseIdx, SeatLayoutTopology topology) {
        if (avail == null || avail.length == 0) {
            return topology.getInitialSellStatus(denseIdx);
        }
        if (readBit(avail, denseIdx)) {
            return SellStatus.NO_SOLD.getCode();
        }
        if (sold != null && readBit(sold, denseIdx)) {
            return SellStatus.SOLD.getCode();
        }
        return SellStatus.LOCK.getCode();
    }

    /**
     * 读取座位图版本号（节目级）。
     */
    public String getSeatVersion(Long programId) {
        return redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION,
                programId, "all"), String.class);
    }

    private boolean readBit(byte[] bitmap, int bitOffset) {
        int byteIndex = bitOffset >>> 3;
        if (byteIndex >= bitmap.length) {
            return false;
        }
        return (bitmap[byteIndex] & (1 << (7 - (bitOffset & 7)))) != 0;
    }

    /**
     * 获取座位关联信息（演出时间 + 票档 + 票价区间座位 Map）。
     * @throws TicketFlowFrameException 节目不允许选座（{@code PROGRAM_NOT_ALLOW_CHOOSE_SEAT}）
     */
    public SeatRelateInfoVo relateInfo(ProgramVo programVo, SeatListDto seatListDto) {
        SeatRelateInfoVo seatRelateInfoVo = new SeatRelateInfoVo();
        if (BusinessStatus.NO.getCode().equals(programVo.getPermitChooseSeat())) {
            throw new TicketFlowFrameException(BaseCode.PROGRAM_NOT_ALLOW_CHOOSE_SEAT);
        }
        ProgramShowTime programShowTime =
                showTimeService.getShowTime(seatListDto.getProgramId());
        List<TicketCategoryVo> ticketCategoryVoList = ticketCategoryService
                .listTicketCategoryByProgramId(programVo.getId(), programShowTime.getShowTime());

        long expireSeconds = CacheTtlUtil.calculateExpireSeconds(programShowTime.getShowTime());
        List<Integer> rowCodes = seatListDto.getRowCodes();
        List<SeatVo> seatVos = new ArrayList<>();
        for (TicketCategoryVo ticketCategoryVo : ticketCategoryVoList) {
            if (CollectionUtil.isEmpty(rowCodes)) {
                seatVos.addAll(listSeat(seatListDto.getProgramId(), ticketCategoryVo.getId(),
                        expireSeconds, TimeUnit.SECONDS));
            } else {
                seatVos.addAll(listSeatByRows(seatListDto.getProgramId(), ticketCategoryVo.getId(),
                        rowCodes, expireSeconds, TimeUnit.SECONDS));
            }
        }

        Map<String, List<SeatVo>> seatVoMap =
                seatVos.stream().collect(Collectors.groupingBy(seatVo -> seatVo.getPrice().toString()));
        seatRelateInfoVo.setProgramId(programVo.getId());
        seatRelateInfoVo.setPlace(programVo.getPlace());
        seatRelateInfoVo.setShowTime(programShowTime.getShowTime());
        seatRelateInfoVo.setShowWeekTime(programShowTime.getShowWeekTime());
        java.util.TreeSet<String> priceSet = new java.util.TreeSet<>(seatVoMap.keySet());
        if (CollectionUtil.isNotEmpty(rowCodes)) {
            for (TicketCategoryVo ticketCategoryVo : ticketCategoryVoList) {
                if (ticketCategoryVo.getPrice() != null) {
                    priceSet.add(ticketCategoryVo.getPrice().toString());
                }
            }
        }
        seatRelateInfoVo.setPriceList(new ArrayList<>(priceSet));
        seatRelateInfoVo.setSeatVoMap(seatVoMap);
        seatRelateInfoVo.setSeatVersion(getSeatVersion(programVo.getId()));
        return seatRelateInfoVo;
    }

    /**
     * 获取按排分组的未售座位索引（用于不选座自动配座/兼容查询）。
     */
    public Map<String, List<SeatVo>> getRowSeatIndex(Long programId, Long ticketCategoryId) {
        List<SeatVo> seats = listSeat(programId, ticketCategoryId, 0L, TimeUnit.SECONDS);
        if (CollectionUtil.isEmpty(seats)) {
            return Map.of();
        }
        return seats.stream()
                .filter(seat -> SellStatus.NO_SOLD.getCode().equals(seat.getSellStatus()))
                .filter(seat -> seat.getRowCode() != null)
                .collect(Collectors.groupingBy(seat -> String.valueOf(seat.getRowCode()),
                        LinkedHashMap::new, Collectors.toList()));
    }
}
