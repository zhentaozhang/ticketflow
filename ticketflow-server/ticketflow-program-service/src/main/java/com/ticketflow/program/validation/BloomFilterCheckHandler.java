package com.ticketflow.program.validation;

import com.ticketflow.program.dto.ProgramGetDto;
import lombok.RequiredArgsConstructor;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.CompositeCheckType;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.redisson.handler.BloomFilterHandler;
import com.ticketflow.composite.AbstractComposite;
import org.springframework.stereotype.Component;

/**
 * 节目详情查询第一道校验：BloomFilter 判断 programId 是否存在。
 * executeTier=1, executeOrder=1，在详情校验链中最先执行。
 * BloomFilter 不存在该 id → 直接抛出 PROGRAM_NOT_EXIST（快速失败，避免缓存穿透到 DB）
 */
@Component
@RequiredArgsConstructor
public class BloomFilterCheckHandler extends AbstractComposite<ProgramGetDto> {
    
    private final BloomFilterHandler bloomFilterHandler;
    /**
     * 校验 programId 是否在 BloomFilter 中存在，不存在则快速失败。
     *
     * @param param 节目查询参数
     * @throws TicketFlowFrameException 节目不存在（{@code PROGRAM_NOT_EXIST}）
     */
    @Override
    protected void execute(final ProgramGetDto param) {
        boolean contains = bloomFilterHandler.contains(String.valueOf(param.getId()));
        if (!contains) {
            throw new TicketFlowFrameException(BaseCode.PROGRAM_NOT_EXIST);
        }
    }
    
    /**
     * 返回校验链类型（节目详情校验）。
     *
     * @return PROGRAM_DETAIL_CHECK
     */
    @Override
    public String type() {
        return CompositeCheckType.PROGRAM_DETAIL_CHECK.getValue();
    }
    
    /**
     * 执行层级（第 1 层，最早执行）。
     *
     * @return 1
     */
    @Override
    public Integer executeTier() {
        return 1;
    }
    
    /**
     * 同层级中的执行顺序（第 1 个）。
     *
     * @return 1
     */
    @Override
    public Integer executeOrder() {
        return 1;
    }
}
