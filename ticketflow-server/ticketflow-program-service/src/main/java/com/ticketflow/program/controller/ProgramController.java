package com.ticketflow.program.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.program.dto.ProgramGetDto;
import com.ticketflow.program.dto.ProgramListDto;
import com.ticketflow.contract.dto.ProgramPageListDto;
import com.ticketflow.program.dto.ProgramRecommendListDto;
import com.ticketflow.program.dto.ProgramSearchDto;
import com.ticketflow.page.PageVo;
import com.ticketflow.program.service.program.ProgramService;
import com.ticketflow.program.vo.ProgramHomeVo;
import com.ticketflow.contract.vo.ProgramListVo;
import com.ticketflow.program.vo.ProgramVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 节目 API——节目详情/列表搜索/推荐查询
 */
@RestController
@RequestMapping("/program")
@Tag(name = "program", description = "节目")
@RequiredArgsConstructor
public class ProgramController {

    private final ProgramService programService;
    /**
     * 节目搜索：优先走 Elasticsearch，ES 异常时降级为数据库按分类/时间过滤的分页查询。
     */
    @Operation(summary = "搜索")
    @PostMapping(value = "/search")
    public ApiResponse<PageVo<ProgramListVo>> search(@Valid @RequestBody ProgramSearchDto programSearchDto) {
        return ApiResponse.ok(programService.search(programSearchDto));
    }

    /**
     * 首页节目列表（按分类/城市等条件筛选，ES 优先、异常降级 DB）。
     */
    @Operation(summary = "查询主页列表")
    @PostMapping(value = "/home/list")
    public ApiResponse<List<ProgramHomeVo>> selectHomeList(@Valid @RequestBody ProgramListDto programListDto) {
        return ApiResponse.ok(programService.selectHomeList(programListDto));
    }

    /**
     * 节目分页列表（管理/筛选场景，ES 优先、异常降级 DB）。
     */
    @Operation(summary = "查询分页列表")
    @PostMapping(value = "/page")
    public ApiResponse<PageVo<ProgramListVo>> selectPage(@Valid @RequestBody ProgramPageListDto programPageListDto) {
        return ApiResponse.ok(programService.selectPage(programPageListDto));
    }

    /**
     * 推荐节目列表。
     */
    @Operation(summary = "查询推荐列表")
    @PostMapping(value = "/recommend/list")
    public ApiResponse<List<ProgramListVo>> recommendList(@Valid @RequestBody ProgramRecommendListDto programRecommendListDto) {
        return ApiResponse.ok(programService.recommendList(programRecommendListDto));
    }

    /**
     * 节目详情：返回节目、演出时间、票档与座位相关信息（带缓存）。
     */
    @Operation(summary = "查询详情(根据id)")
    @PostMapping(value = "/detail")
    public ApiResponse<ProgramVo> getDetail(@Valid @RequestBody ProgramGetDto programGetDto) {
        return ApiResponse.ok(programService.detail(programGetDto));
    }
}
