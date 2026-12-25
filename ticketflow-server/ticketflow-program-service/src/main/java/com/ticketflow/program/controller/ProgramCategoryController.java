package com.ticketflow.program.controller;

import com.ticketflow.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import com.ticketflow.program.dto.ParentProgramCategoryDto;
import com.ticketflow.program.dto.ProgramCategoryDto;
import com.ticketflow.program.service.program.ProgramCategoryService;
import com.ticketflow.program.vo.ProgramCategoryVo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 节目分类 API——节目类型列表/分类查询
 */
@RestController
@RequestMapping("/program/category")
@Tag(name = "program-category", description = "节目类型")
@RequiredArgsConstructor
public class ProgramCategoryController {

    private final ProgramCategoryService programCategoryService;
    @Operation(summary = "通过类型查询节目类型")
    @PostMapping(value = "/selectByType")
    public ApiResponse<List<ProgramCategoryVo>> selectByType(@Valid @RequestBody ProgramCategoryDto programCategoryDto) {
        return ApiResponse.ok(programCategoryService.selectByType(programCategoryDto));
    }

    @Operation(summary = "通过父节目类型查询子节目类型")
    @PostMapping(value = "/selectByParentProgramCategoryId")
    public ApiResponse<List<ProgramCategoryVo>> selectByParentProgramCategoryId(@Valid @RequestBody ParentProgramCategoryDto parentProgramCategoryDto) {
        return ApiResponse.ok(programCategoryService.selectByParentProgramCategoryId(parentProgramCategoryDto));
    }
}
