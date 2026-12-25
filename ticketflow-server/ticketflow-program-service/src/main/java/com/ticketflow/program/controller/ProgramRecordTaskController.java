package com.ticketflow.program.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.contract.dto.ProgramRecordTaskListDto;
import com.ticketflow.contract.dto.ProgramRecordTaskUpdateDto;
import com.ticketflow.program.service.inventory.ProgramRecordTaskService;
import com.ticketflow.contract.vo.ProgramRecordTaskVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 节目对账任务 API——运营端对账任务管理
 */
@RestController
@RequestMapping("/program/record/task")
@Tag(name = "program-record-task", description = "节目对账记录任务")
@RequiredArgsConstructor
public class ProgramRecordTaskController {
    
    private final ProgramRecordTaskService programRecordTaskService;
    
    @Operation(summary  = "获取节目对账记录任务集合")
    @PostMapping(value = "/select")
    public ApiResponse<List<ProgramRecordTaskVo>> select(@Valid @RequestBody ProgramRecordTaskListDto programRecordTaskListDto) {
        return ApiResponse.ok(programRecordTaskService.select(programRecordTaskListDto));
    }
    
    @Operation(summary  = "修改节目对账记录任务集合")
    @PostMapping(value = "/update")
    public ApiResponse<Integer> update(@Valid @RequestBody ProgramRecordTaskUpdateDto programRecordTaskUpdateDto) {
        return ApiResponse.ok(programRecordTaskService.updateByCreateTime(programRecordTaskUpdateDto));
    }
}
