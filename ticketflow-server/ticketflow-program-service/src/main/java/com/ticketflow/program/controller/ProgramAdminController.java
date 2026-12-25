package com.ticketflow.program.controller;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.program.entity.Program;
import com.ticketflow.program.entity.Seat;
import com.ticketflow.program.entity.TicketCategory;
import com.ticketflow.program.service.program.ProgramAdminService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 后台管理 API：节目 / 票档 / 座位 CRUD、上下架、库存重置。
 * <p>
 * 整个 {@code /program/admin/**} 前缀由网关管理端令牌过滤器保护；
 * 本控制器不做身份判断，避免"网关放了、服务又漏了"两套逻辑。
 * <p>
 * 当前前端没有消费方，{@code TICKETFLOW_ADMIN_TOKEN} 为空时网关按 404 兜底；
 * 接入管理端前不要当作可用功能。
 */
@RestController
@RequestMapping("/program/admin")
@Tag(name = "program-admin", description = "节目后台管理")
@RequiredArgsConstructor
public class ProgramAdminController {

    private final ProgramAdminService programAdminService;

    @Operation(summary = "新增/更新节目")
    @PostMapping("/program/save")
    public ApiResponse<Program> saveProgram(@RequestBody @Valid Program program) {
        return ApiResponse.ok(programAdminService.saveProgram(program));
    }

    @Operation(summary = "更新节目")
    @PostMapping("/program/update")
    public ApiResponse<Program> updateProgram(@RequestBody @Valid Program program) {
        return ApiResponse.ok(programAdminService.updateProgram(program));
    }

    @Operation(summary = "节目上下架")
    @PostMapping("/program/publish")
    public ApiResponse<Boolean> publish(@RequestBody @Valid PublishRequest request) {
        return ApiResponse.ok(programAdminService.publish(request.getProgramId(), request.getPublished()));
    }

    @Operation(summary = "新增票档")
    @PostMapping("/ticket-category/save")
    public ApiResponse<TicketCategory> saveTicketCategory(@RequestBody @Valid TicketCategory ticketCategory) {
        return ApiResponse.ok(programAdminService.saveTicketCategory(ticketCategory));
    }

    @Operation(summary = "更新票档")
    @PostMapping("/ticket-category/update")
    public ApiResponse<TicketCategory> updateTicketCategory(@RequestBody @Valid TicketCategory ticketCategory) {
        return ApiResponse.ok(programAdminService.updateTicketCategory(ticketCategory));
    }

    @Operation(summary = "删除票档")
    @PostMapping("/ticket-category/delete")
    public ApiResponse<Boolean> deleteTicketCategory(@RequestBody @Valid IdRequest request) {
        return ApiResponse.ok(programAdminService.deleteTicketCategory(request.getId()));
    }

    @Operation(summary = "重置票档库存")
    @PostMapping("/ticket-category/reset-stock")
    public ApiResponse<Boolean> resetStock(@RequestBody @Valid IdRequest request) {
        return ApiResponse.ok(programAdminService.resetTicketCategoryStock(request.getId()));
    }

    @Operation(summary = "批量新增座位")
    @PostMapping("/seat/batch-save")
    public ApiResponse<Integer> batchSaveSeats(@RequestBody @Valid SeatBatchRequest request) {
        return ApiResponse.ok(programAdminService.batchSaveSeats(
                request.getProgramId(), request.getTicketCategoryId(), request.getSeatList()));
    }

    @Operation(summary = "删除座位")
    @PostMapping("/seat/delete")
    public ApiResponse<Boolean> deleteSeat(@RequestBody @Valid IdRequest request) {
        return ApiResponse.ok(programAdminService.deleteSeat(request.getId()));
    }

    @Operation(summary = "重置票档座位状态")
    @PostMapping("/seat/reset")
    public ApiResponse<Integer> resetSeats(@RequestBody @Valid SeatResetRequest request) {
        return ApiResponse.ok(programAdminService.resetSeats(
                request.getProgramId(), request.getTicketCategoryId()));
    }

    @Data
    public static class PublishRequest {
        @NotNull
        private Long programId;
        @NotNull
        private Boolean published;
    }

    @Data
    public static class IdRequest {
        @NotNull
        private Long id;
    }

    @Data
    public static class SeatBatchRequest {
        @NotNull
        private Long programId;
        @NotNull
        private Long ticketCategoryId;
        @NotNull
        private List<Seat> seatList;
    }

    @Data
    public static class SeatResetRequest {
        @NotNull
        private Long programId;
        @NotNull
        private Long ticketCategoryId;
    }
}
