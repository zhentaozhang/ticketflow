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
    
    @Operation(summary  = "扣减库存相关操作")
    @PostMapping(value = "/reduce/remain/number")
    public ApiResponse<Boolean> operateSeatLockAndTicketCategoryRemainNumber(@Valid @RequestBody ReduceRemainNumberDto reduceRemainNumberDto) {
        return ApiResponse.ok(programService.operateSeatLockAndTicketCategoryRemainNumber(reduceRemainNumberDto));
    }
    
    @Operation(summary  = "订单支付成功或者取消订单后对节目服务库的相关操作")
    @PostMapping(value = "/operate/program/data")
    public ApiResponse<Boolean> operateProgramData(@Valid @RequestBody ProgramOperateDataDto programOperateDataDto){
        return ApiResponse.ok(programService.operateProgramData(programOperateDataDto));
    }

    @Operation(summary  = "查询座位售卖状态（订单服务核对节目服务DB是否已收敛）")
    @PostMapping(value = "/seat/status")
    public ApiResponse<List<SeatSellStatusVo>> selectSeatSellStatus(@Valid @RequestBody SeatSellStatusDto seatSellStatusDto){
        return ApiResponse.ok(programService.selectSeatSellStatus(seatSellStatusDto));
    }

    @Operation(summary = "释放座位进入暗池并撮合候补")
    @PostMapping(value = "/waitlist/darkpool/release")
    public ApiResponse<List<WaitlistMatchResult>> releaseToDarkPool(@RequestBody DarkPoolReleaseDto dto) {
        return ApiResponse.ok(darkPoolService.releaseAndMatch(dto));
    }

    @Operation(summary = "回滚暗池撮合占用的座位归属（建单失败/候补失效）")
    @PostMapping(value = "/waitlist/darkpool/rollback")
    public ApiResponse<Integer> rollbackDarkPoolMatch(@RequestBody DarkPoolRollbackDto dto) {
        return ApiResponse.ok(darkPoolService.rollbackMatched(dto));
    }


}
