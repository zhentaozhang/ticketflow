package com.ticketflow.program.controller;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.program.service.seat.SeatBitsetService;
import com.ticketflow.program.vo.SeatBitmapVo;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 座位位图接口（轻量增量渲染）。
 */
@RestController
@RequestMapping("/seat")
@RequiredArgsConstructor
public class SeatBitmapController {

    private final SeatBitsetService seatBitsetService;

    @GetMapping("/bitmap")
    public ResponseEntity<ApiResponse<SeatBitmapVo>> bitmap(
            @RequestParam("programId") Long programId,
            @RequestParam("ticketCategoryId") Long ticketCategoryId,
            @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch) {
        SeatBitmapVo vo = seatBitsetService.getBitmap(programId, ticketCategoryId);
        if (vo.getVersion() != null && vo.getVersion().equals(ifNoneMatch)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).build();
        }
        return ResponseEntity.ok(ApiResponse.ok(vo));
    }
}
