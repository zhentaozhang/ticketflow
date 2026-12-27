package com.ticketflow.contract.client;

import com.ticketflow.api.ApiResponse;
import com.ticketflow.contract.domain.WaitlistMatchResult;
import com.ticketflow.contract.dto.DarkPoolReleaseDto;
import com.ticketflow.contract.dto.*;
import com.ticketflow.contract.vo.ProgramRecordTaskVo;
import com.ticketflow.contract.vo.SeatSellStatusVo;
import com.ticketflow.contract.vo.TicketCategoryDetailVo;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;

import java.util.List;

import static com.ticketflow.constant.Constant.SPRING_INJECT_PREFIX_DISTINCTION_NAME;

/**
 * 节目服务 Feign 客户端（声明式 HTTP 调用）。
 * order-service 通过此接口调用节目服务的座位锁定/余票扣减、
 * 票档查询、对账记录维护等内部接口
 */
@FeignClient(value = SPRING_INJECT_PREFIX_DISTINCTION_NAME+"-"+"program-service",
        contextId = "programClient")
//                ↑ Nacos 服务名  ↑ order-service 下单时锁座/扣余量用
//                显式 contextId（固定字符串）→ feign.client.config.programClient.* 超时配置与前缀解耦
public interface ProgramClient {
    
    /**
     * 锁座 + 扣减票档余量（核心并发控制点）
     * order-service 创建订单时调用，保证座位和余量原子操作
     */
    @PostMapping("/program/interior/reduce/remain/number")
    ApiResponse<Boolean> operateSeatLockAndTicketCategoryRemainNumber(ReduceRemainNumberDto reduceRemainNumberDto);

    /**
     * 查询票档集合（价格+余量）
     */
    @PostMapping(value = "/ticket/category/select/list")
    ApiResponse<List<TicketCategoryDetailVo>> selectList(TicketCategoryListDto ticketCategoryDto);
    
    /**
     * 查询节目对账记录任务
     */
    @PostMapping(value = "/program/record/task/select")
    ApiResponse<List<ProgramRecordTaskVo>> select(ProgramRecordTaskListDto programRecordTaskListDto);
    
    /**
     * 修改节目对账记录任务
     */
    @PostMapping(value = "/program/record/task/update")
    ApiResponse<Integer> update(ProgramRecordTaskUpdateDto programRecordTaskUpdateDto);
    
    /**
     * 支付成功/取消订单后操作节目数据（释放座位/恢复余量）
     */
    @PostMapping(value = "/program/interior/operate/program/data")
    ApiResponse<Boolean> operateProgramData(ProgramOperateDataDto programOperateDataDto);

    /**
     * 查询座位当前售卖状态。
     * 订单服务支付/取消后用它对账"节目服务 DB 是否已经收敛到目标状态"：
     * operateProgramData 的响应可能丢失，重试前必须先分清"已生效"和"没生效"。
     */
    @PostMapping(value = "/program/interior/seat/status")
    ApiResponse<List<SeatSellStatusVo>> selectSeatSellStatus(SeatSellStatusDto seatSellStatusDto);

    /**
     * 释放座位进入暗池并立即尝试撮合候补（订单取消/退款释放座位时调用）。
     * 返回命中的候补与预生成订单号，由订单服务完成兑现建单；未命中则座位留在暗池等待回流。
     */
    @PostMapping("/program/interior/waitlist/darkpool/release")
    ApiResponse<List<WaitlistMatchResult>> releaseToDarkPool(DarkPoolReleaseDto dto);

    /**
     * 暗池撮合后建单失败/候补已失效时，回滚预生成订单号对座位归属的占用
     */
    @PostMapping("/program/interior/waitlist/darkpool/rollback")
    ApiResponse<Integer> rollbackDarkPoolMatch(DarkPoolRollbackDto dto);



}
