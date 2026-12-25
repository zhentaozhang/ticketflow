package com.ticketflow.service;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollectionUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketflow.core.RedisKeyManage;
import com.ticketflow.dto.SeatListDto;
import com.ticketflow.entity.ProgramShowTime;
import com.ticketflow.entity.Seat;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.BusinessStatus;
import com.ticketflow.enums.SellStatus;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.mapper.SeatMapper;
import com.ticketflow.redis.RedisCache;
import com.ticketflow.redis.RedisKeyBuild;
import com.ticketflow.service.enums.SeatType;
import com.ticketflow.util.CacheTtlUtil;
import com.ticketflow.vo.ProgramVo;
import com.ticketflow.vo.SeatRelateInfoVo;
import com.ticketflow.vo.SeatVo;
import com.ticketflow.vo.TicketCategoryVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 座位管理与选座查询。
 * <p>
 * 座位元数据（价格/排号/列号/类型）直接从 DB 读取；座位售卖状态以 Bitset 位图
 * （avail_bm / sold_bm）为权威，Hash 三区缓存已退役。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeatService {

    private final RedisCache redisCache;
    private final SeatMapper seatMapper;
    private final ProgramShowTimeService programShowTimeService;
    private final TicketCategoryService ticketCategoryService;

    /**
     * 查询某票档全部座位：DB 元数据 + 位图权威状态，按排/列排序返回。
     */
    public List<SeatVo> listSeat(Long programId, Long ticketCategoryId, Long expireTime, TimeUnit timeUnit) {
        LambdaQueryWrapper<Seat> wrapper = Wrappers.lambdaQuery(Seat.class)
                .eq(Seat::getProgramId, programId)
                .eq(Seat::getTicketCategoryId, ticketCategoryId);
        List<Seat> seats = seatMapper.selectList(wrapper);
        if (CollectionUtil.isEmpty(seats)) {
            return new ArrayList<>();
        }
        List<SeatVo> seatVoList = new ArrayList<>(seats.size());
        for (Seat seat : seats) {
            SeatVo seatVo = new SeatVo();
            BeanUtil.copyProperties(seat, seatVo);
            seatVo.setSeatTypeName(SeatType.getMsg(seat.getSeatType()));
            seatVoList.add(seatVo);
        }
        applyBitmapState(programId, ticketCategoryId, seatVoList);
        seatVoList.sort(Comparator.comparingInt(SeatVo::getRowCode).thenComparingInt(SeatVo::getColCode));
        return seatVoList;
    }

    /**
     * 按排读取座位（选座页可视区域）。
     */
    public List<SeatVo> listSeatByRows(Long programId, Long ticketCategoryId, List<Integer> rowCodes,
                                       Long expireTime, TimeUnit timeUnit) {
        List<SeatVo> allSeats = listSeat(programId, ticketCategoryId, expireTime, timeUnit);
        if (CollectionUtil.isEmpty(rowCodes)) {
            return allSeats;
        }
        Set<Integer> wanted = rowCodes.stream().filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        return allSeats.stream()
                .filter(seat -> seat.getRowCode() != null && wanted.contains(seat.getRowCode()))
                .collect(Collectors.toList());
    }

    /**
     * 读取座位图版本号（节目级）。
     */
    public String getSeatVersion(Long programId) {
        return redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM_SEAT_VERSION,
                programId, "all"), String.class);
    }

    /**
     * 读路径以位图为权威座位状态：用 avail_bm/sold_bm 覆盖返回座位的 sellStatus。
     */
    private void applyBitmapState(Long programId, Long ticketCategoryId, List<SeatVo> seatVoList) {
        if (CollectionUtil.isEmpty(seatVoList)) {
            return;
        }
        byte[] avail = redisCache.getBytes(RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_AVAIL_BITMAP, programId, ticketCategoryId));
        if (avail == null || avail.length == 0) {
            return;
        }
        byte[] sold = redisCache.getBytes(RedisKeyBuild.createRedisKey(
                RedisKeyManage.PROGRAM_SEAT_SOLD_BITMAP, programId, ticketCategoryId));
        List<String> seatIds = seatVoList.stream().map(seat -> String.valueOf(seat.getId())).toList();
        Map<String, String> denseMap;
        try {
            denseMap = redisCache.multiGetForHashWithNulls(RedisKeyBuild.createRedisKey(
                    RedisKeyManage.PROGRAM_SEAT_DENSE_INDEX, programId, ticketCategoryId), seatIds, String.class);
        } catch (Exception e) {
            log.warn("读取座位密集下标失败 programId : {} categoryId : {}", programId, ticketCategoryId, e);
            return;
        }
        for (SeatVo seat : seatVoList) {
            String denseStr = denseMap.get(String.valueOf(seat.getId()));
            if (denseStr == null) {
                continue;
            }
            int denseIdx;
            try {
                denseIdx = Integer.parseInt(denseStr);
            } catch (NumberFormatException e) {
                continue;
            }
            boolean isAvail = readBit(avail, denseIdx);
            if (isAvail) {
                seat.setSellStatus(SellStatus.NO_SOLD.getCode());
            } else if (sold != null && readBit(sold, denseIdx)) {
                seat.setSellStatus(SellStatus.SOLD.getCode());
            } else {
                seat.setSellStatus(SellStatus.LOCK.getCode());
            }
        }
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
     */
    public SeatRelateInfoVo relateInfo(ProgramVo programVo, SeatListDto seatListDto) {
        SeatRelateInfoVo seatRelateInfoVo = new SeatRelateInfoVo();
        if (BusinessStatus.NO.getCode().equals(programVo.getPermitChooseSeat())) {
            throw new TicketFlowFrameException(BaseCode.PROGRAM_NOT_ALLOW_CHOOSE_SEAT);
        }
        ProgramShowTime programShowTime =
                programShowTimeService.getShowTime(seatListDto.getProgramId());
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
                .sorted(Comparator.comparingInt(SeatVo::getRowCode).thenComparingInt(SeatVo::getColCode))
                .collect(Collectors.groupingBy(seat -> String.valueOf(seat.getRowCode()),
                        LinkedHashMap::new, Collectors.toList()));
    }
}
