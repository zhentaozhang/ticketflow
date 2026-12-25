package com.ticketflow.program.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.contract.dto.TicketCategoryListDto;
import com.ticketflow.program.service.program.TicketCategoryService;
import com.ticketflow.contract.vo.TicketCategoryDetailVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 票档 API——节目票档列表/价格/余量查询
 */
@RestController
@RequestMapping("/ticket/category")
@Tag(name = "ticket-category", description = "票档")
@RequiredArgsConstructor
public class TicketCategoryController {
    
    private final TicketCategoryService ticketCategoryService;
    
    @Operation(summary  = "查询集合(programId和票档id集合查询)")
    @PostMapping(value = "/select/list")
    public ApiResponse<List<TicketCategoryDetailVo>> selectList(@Valid @RequestBody TicketCategoryListDto ticketCategoryDto) {
        return ApiResponse.ok(ticketCategoryService.selectList(ticketCategoryDto));
    }
}
