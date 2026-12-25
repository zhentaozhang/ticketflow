package com.ticketflow.controller;

import com.ticketflow.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.dto.ProgramOperateDataDto;
import com.ticketflow.dto.ReduceRemainNumberDto;
import com.ticketflow.dto.SeatSellStatusDto;
import com.ticketflow.service.ProgramService;
import com.ticketflow.service.ProgramDarkPoolService;
import com.ticketflow.service.SeatBitsetSyncService;
import com.ticketflow.dto.SeatBitsetSyncDto;
import com.ticketflow.dto.DarkPoolReleaseDto;
import com.ticketflow.domain.WaitlistMatchResult;
import com.ticketflow.vo.SeatSellStatusVo;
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
public class ProgramInteriorController {
    
    private final ProgramService programService;
    private final ProgramDarkPoolService programDarkPoolService;
    private final SeatBitsetSyncService seatBitsetSyncService;
    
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
        return ApiResponse.ok(programDarkPoolService.releaseAndMatch(dto));
    }

    @Operation(summary = "同步座位位图状态（内部调用）")
    @PostMapping(value = "/seat/bitset/sync")
    public ApiResponse<Integer> syncSeatBitset(@RequestBody SeatBitsetSyncDto dto) {
        return ApiResponse.ok(seatBitsetSyncService.sync(dto));
    }
}
