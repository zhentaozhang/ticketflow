package com.ticketflow.pay;

import com.ticketflow.enums.BaseCode;
import com.ticketflow.exception.TicketFlowFrameException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 支付策略上下文。根据支付渠道(支付宝/微信)动态选择支付策略处理器。
 */
public class PayStrategyContext {

    private final Map<String, PayStrategyHandler> payStrategyHandlerMap = new HashMap<>(4);

    public PayStrategyContext(List<PayStrategyHandler> payStrategyHandlers) {
        for (PayStrategyHandler payStrategyHandler : payStrategyHandlers) {
            payStrategyHandlerMap.put(payStrategyHandler.getChannel(), payStrategyHandler);
        }
    }

    /**
     * 按支付渠道获取对应策略处理器。
     *
     * @param channel 支付渠道编码
     * @return 支付策略处理器
     * @throws TicketFlowFrameException 渠道未注册策略（{@code PAY_STRATEGY_NOT_EXIST}）
     */
    public PayStrategyHandler get(String channel) {
        return Optional.ofNullable(payStrategyHandlerMap.get(channel)).orElseThrow(
                () -> new TicketFlowFrameException(BaseCode.PAY_STRATEGY_NOT_EXIST));
    }
}
