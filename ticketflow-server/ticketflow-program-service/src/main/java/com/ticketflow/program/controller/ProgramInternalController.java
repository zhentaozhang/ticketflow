package com.ticketflow.program.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.contract.dto.ProgramOperateDataDto;
import com.ticketflow.contract.dto.ReduceRemainNumberDto;
import com.ticketflow.contract.dto.SeatSellStatusDto;
import com.ticketflow.program.service.program.ProgramService;
import com.ticketflow.program.service.darkpool.DarkPoolService;
import com.ticketflow.contract.dto.DarkPoolReleaseDto;
import com.ticketflow.contract.dto.DarkPoolRollbackDto;
import com.ticketflow.contract.domain.WaitlistMatchResult;
import com.ticketflow.contract.vo.SeatSellStatusVo;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;

import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 节目内部 RPC API——仅限服务间 Feign 调用，查询节目/座位/票档数据
 */
@RestController
@RequestMapping("/program/interior")
@RequiredArgsConstructor
public class ProgramInternalController {
    
    private final ProgramService programService;
    private final DarkPoolService darkPoolService;
    
    /**
     * 锁座 + 扣减票档余票（内部 RPC，订单服务建单前同步预扣）。
     * <p>
     * 幂等：锁座记录为 LOCKED 时直接返回成功，RELEASED 时重新锁座，SOLD 时抛状态冲突。
     *
     * @param reduceRemainNumberDto 订单号、节目、座位与票档数量
     * @return true 表示锁座与扣减成功
     */
    @Operation(summary  = "扣减库存相关操作")
    @PostMapping(value = "/reduce/remain/number")
    public ApiResponse<Boolean> operateSeatLockAndTicketCategoryRemainNumber(@Valid @RequestBody ReduceRemainNumberDto reduceRemainNumberDto) {
        return ApiResponse.ok(programService.operateSeatLockAndTicketCategoryRemainNumber(reduceRemainNumberDto));
    }
    
    /**
     * 支付成功 / 取消 / 退款后回写节目侧座位状态与余票（内部 RPC）。
     * <p>
     * 只支持 V2 订单版本；终态重复请求幂等成功，座位归属不匹配时抛状态冲突。
     *
     * @param programOperateDataDto 节目、订单、目标售卖状态与座位列表
     * @return true 表示已收敛到目标状态
     */
    @Operation(summary  = "订单支付成功或者取消订单后对节目服务库的相关操作")
    @PostMapping(value = "/operate/program/data")
    public ApiResponse<Boolean> operateProgramData(@Valid @RequestBody ProgramOperateDataDto programOperateDataDto){
        return ApiResponse.ok(programService.operateProgramData(programOperateDataDto));
    }

    /**
     * 查询座位当前售卖状态（内部 RPC）：订单服务对账时用它确认节目库是否已收敛。
     *
     * @param seatSellStatusDto 节目 id 与座位 id 列表
     * @return 存在座位的当前售卖状态
     */
    @Operation(summary  = "查询座位售卖状态（订单服务核对节目服务DB是否已收敛）")
    @PostMapping(value = "/seat/status")
    public ApiResponse<List<SeatSellStatusVo>> selectSeatSellStatus(@Valid @RequestBody SeatSellStatusDto seatSellStatusDto){
        return ApiResponse.ok(programService.selectSeatSellStatus(seatSellStatusDto));
    }

    /**
     * 释放座位进入暗池并立即撮合候补（内部 RPC，订单取消/退款释放座位时调用）。
     *
     * @param dto 节目、票档与释放的座位 id 列表
     * @return 撮合结果（可能为空）
     */
    @Operation(summary = "释放座位进入暗池并撮合候补")
    @PostMapping(value = "/waitlist/darkpool/release")
    public ApiResponse<List<WaitlistMatchResult>> releaseToDarkPool(@RequestBody DarkPoolReleaseDto dto) {
        return ApiResponse.ok(darkPoolService.releaseAndMatch(dto));
    }

    /**
     * 回滚暗池撮合占用的座位归属（内部 RPC，建单失败或候补失效时调用）。
     *
     * @param dto 节目、票档、订单号与座位 id 列表
     * @return 回滚成功的座位数
     */
    @Operation(summary = "回滚暗池撮合占用的座位归属（建单失败/候补失效）")
    @PostMapping(value = "/waitlist/darkpool/rollback")
    public ApiResponse<Integer> rollbackDarkPoolMatch(@RequestBody DarkPoolRollbackDto dto) {
        return ApiResponse.ok(darkPoolService.rollbackMatched(dto));
    }


}
