package com.ticketflow.program.validation;

import cn.hutool.core.collection.CollectionUtil;
import com.ticketflow.program.dto.ProgramOrderCreateDto;
import com.ticketflow.contract.dto.SeatDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 订单创建参数校验（Composite 第一级校验节点）。
 * 校验内容：
 *   选座模式：seatDtoList 每项 id/ticketCategoryId/rowCode/colCode/price 非空
 *   自动匹配：ticketCategoryId/ticketCount 非空且 > 0
 *   购票人去重 + 人数与座位数一致
 */
@Component
public class OrderCreateCheckHandler extends AbstractCheckHandler {
    
    /**
     * 校验订单创建参数：购票人去重、选座字段完整性或票数合法性。
     *
     * @param programOrderCreateDto 订单创建参数
     * @throws TicketFlowFrameException 购票人为空/重复、座位字段缺失、票档或票数非法（{@code TICKET_USER_*}、{@code SEAT_*}、{@code TICKET_*} 错误码）
     */
    @Override
    protected void execute(final ProgramOrderCreateDto programOrderCreateDto) {
        List<SeatDto> seatDtoList = programOrderCreateDto.getSeatDtoList();
        List<Long> ticketUserIdList = programOrderCreateDto.getTicketUserIdList();
        // 购票人列表是后面所有分支的前提：先判空再 stream，避免 @Valid 之前就抛 NPE（那是 500 而不是业务码）
        if (CollectionUtil.isEmpty(ticketUserIdList)) {
            throw new TicketFlowFrameException(BaseCode.TICKET_USER_EMPTY);
        }
        Map<Long, List<Long>> ticketUserIdMap = 
                ticketUserIdList.stream().collect(Collectors.groupingBy(ticketUserId -> ticketUserId));
        for (List<Long> value : ticketUserIdMap.values()) {
            if (value.size() > 1) {
                throw new TicketFlowFrameException(BaseCode.TICKET_USER_ID_REPEAT);
            }
        }
        if (CollectionUtil.isNotEmpty(seatDtoList)) {
            if (seatDtoList.size() != programOrderCreateDto.getTicketUserIdList().size()) {
                throw new TicketFlowFrameException(BaseCode.TICKET_USER_COUNT_UNEQUAL_SEAT_COUNT);
            }
            for (SeatDto seatDto : seatDtoList) {
                if (Objects.isNull(seatDto.getId())) {
                    throw new TicketFlowFrameException(BaseCode.SEAT_ID_EMPTY);
                }
                if (Objects.isNull(seatDto.getTicketCategoryId())) {
                    throw new TicketFlowFrameException(BaseCode.SEAT_TICKET_CATEGORY_ID_EMPTY);
                }
                if (Objects.isNull(seatDto.getRowCode())) {
                    throw new TicketFlowFrameException(BaseCode.SEAT_ROW_CODE_EMPTY);
                }
                if (Objects.isNull(seatDto.getColCode())) {
                    throw new TicketFlowFrameException(BaseCode.SEAT_COL_CODE_EMPTY);
                }
                if (Objects.isNull(seatDto.getPrice())) {
                    throw new TicketFlowFrameException(BaseCode.SEAT_PRICE_EMPTY);
                }
            }
        }else {
            if (Objects.isNull(programOrderCreateDto.getTicketCategoryId())) {
                throw new TicketFlowFrameException(BaseCode.TICKET_CATEGORY_NOT_EXIST);
            }
            if (Objects.isNull(programOrderCreateDto.getTicketCount())) {
                throw new TicketFlowFrameException(BaseCode.TICKET_COUNT_NOT_EXIST);
            }
            if (programOrderCreateDto.getTicketCount() <= 0) {
                throw new TicketFlowFrameException(BaseCode.TICKET_COUNT_ERROR);
            }
            // 自动匹配（不选座）同样必须保证「购票人数量 >= 票数」：
            // 否则下游按 index 取购票人会抛 IndexOutOfBoundsException —— 库存已扣、用户拿到 500、
            // 且没有任何业务码可归因。
            if (ticketUserIdList.size() < programOrderCreateDto.getTicketCount()) {
                throw new TicketFlowFrameException(BaseCode.TICKET_USER_COUNT_UNEQUAL_SEAT_COUNT);
            }
        }
    }
    /**
     * 执行层级（第 1 层，最先执行）。
     *
     * @return 1
     */
    @Override
    public Integer executeTier() {
        return 1;
    }

    /**
     * 同层级中的执行顺序（第 1 个）。
     *
     * @return 1
     */
    @Override
    public Integer executeOrder() {
        return 1;
    }
}