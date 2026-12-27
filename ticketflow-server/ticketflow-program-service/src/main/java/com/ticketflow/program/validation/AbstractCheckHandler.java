package com.ticketflow.program.validation;

import com.ticketflow.program.dto.ProgramOrderCreateDto;
import com.ticketflow.enums.CompositeCheckType;
import com.ticketflow.composite.AbstractComposite;

/**
 * 节目订单创建参数验证基类（Composite 校验链中的节点）。
 * 继承 {@code AbstractComposite<ProgramOrderCreateDto>}，固定 type = PROGRAM_ORDER_CREATE_CHECK。
 * 子类实现 execute() 完成单项校验（参数/用户/频率等），
 * 由 CompositeContainer 按 tier/order 排序后顺序执行。
 *
 * 订单创建校验链：参数检查 → 节目配置与限购 → 购票人归属
 */
public abstract class AbstractCheckHandler extends AbstractComposite<ProgramOrderCreateDto> {
    
    /**
     * 返回校验链类型（订单创建校验）。
     *
     * @return PROGRAM_ORDER_CREATE_CHECK
     */
    @Override
    public String type() {
        return CompositeCheckType.PROGRAM_ORDER_CREATE_CHECK.getValue();
    }
}
