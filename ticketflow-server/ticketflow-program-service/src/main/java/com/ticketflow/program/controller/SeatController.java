package com.ticketflow.program.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.program.dto.ProgramGetDto;
import com.ticketflow.program.dto.SeatListDto;
import com.ticketflow.program.service.program.ProgramService;
import com.ticketflow.program.service.seat.SeatService;
import com.ticketflow.program.vo.ProgramVo;
import com.ticketflow.program.vo.SeatRelateInfoVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/**
 * 座位 API——购票人关联座位与价格查询
 */
@RestController
@RequestMapping("/seat")
@Tag(name = "seat", description = "座位")
@RequiredArgsConstructor
public class SeatController {

    private final SeatService seatService;
    private final ProgramService programService;
    @Operation(summary = "查询座位相关信息")
    @PostMapping(value = "/relate/info")
    public ApiResponse<SeatRelateInfoVo> relateInfo(@Valid @RequestBody SeatListDto seatListDto) {
        ProgramVo programVo = resolveProgram(seatListDto.getProgramId());
        // 版本一致：直接告诉前端「沿用本地那份」，不读 Redis、不传座位体。
        // 选座页刷新/来回切换时这一步能省掉整张座位图的传输与反序列化。
        String requestedVersion = seatListDto.getSeatVersion();
        if (requestedVersion != null && !requestedVersion.isEmpty()) {
            String currentVersion = seatService.getSeatVersion(programVo.getId());
            if (currentVersion != null && currentVersion.equals(requestedVersion)) {
                SeatRelateInfoVo notModified = new SeatRelateInfoVo();
                notModified.setProgramId(programVo.getId());
                notModified.setSeatVersion(currentVersion);
                notModified.setNotModified(Boolean.TRUE);
                return ApiResponse.ok(notModified);
            }
        }
        return ApiResponse.ok(seatService.relateInfo(programVo, seatListDto));
    }

    /**
     * 解析节目：先走两级缓存，miss 再回源详情（含缓存重建与热点保护）。
     * <p>
     * 节目读取放在控制器而不是座位服务里，是为了让座位模块保持对节目模块零依赖——
     * 两边互相注入过，会在 Spring 启动期形成隐形环。
     */
    private ProgramVo resolveProgram(Long programId) {
        ProgramVo programVo = programService.getLocalOnly(programId);
        if (Objects.nonNull(programVo)) {
            return programVo;
        }
        ProgramGetDto programGetDto = new ProgramGetDto();
        programGetDto.setId(programId);
        return programService.detail(programGetDto);
    }
}