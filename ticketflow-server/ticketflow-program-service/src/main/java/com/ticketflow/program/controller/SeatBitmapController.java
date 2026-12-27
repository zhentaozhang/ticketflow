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

    /**
     * 座位位图快照（可售/已售位图 Base64、拓扑描述符与版本号）。
     * <p>
     * 客户端携带 {@code If-None-Match} 且与当前版本号一致时返回 304，用于轻量增量刷新。
     *
     * @param programId        节目 id
     * @param ticketCategoryId 票档 id
     * @param ifNoneMatch      客户端已持有的座位图版本号（可选）
     * @return 200 + 位图快照，或 304 未变更
     */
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
