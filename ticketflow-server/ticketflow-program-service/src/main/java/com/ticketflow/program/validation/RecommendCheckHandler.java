package com.ticketflow.program.validation;

import com.ticketflow.program.dto.ProgramRecommendListDto;
import com.ticketflow.enums.BaseCode;
import com.ticketflow.enums.CompositeCheckType;
import com.ticketflow.exception.TicketFlowFrameException;
import com.ticketflow.composite.AbstractComposite;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * 节目推荐查询参数校验。
 * areaId / parentProgramCategoryId / programId 至少需要传一个
 */
@Component
public class RecommendCheckHandler extends AbstractComposite<ProgramRecommendListDto> {
    
    /**
     * 校验推荐查询参数：areaId / parentProgramCategoryId / programId 至少提供一个。
     *
     * @param param 推荐列表查询参数
     * @throws TicketFlowFrameException 三个条件均为空（{@code PARAMETERS_CANNOT_BE_EMPTY}）
     */
    @Override
    protected void execute(final ProgramRecommendListDto param) {
        if (Objects.isNull(param.getAreaId()) && 
                Objects.isNull(param.getParentProgramCategoryId()) &&
                Objects.isNull(param.getProgramId())) {
            throw new TicketFlowFrameException(BaseCode.PARAMETERS_CANNOT_BE_EMPTY);
        }
    }
    
    /**
     * 返回校验链类型（节目推荐校验）。
     *
     * @return PROGRAM_RECOMMEND_CHECK
     */
    @Override
    public String type() {
        return CompositeCheckType.PROGRAM_RECOMMEND_CHECK.getValue();
    }
    
    /**
     * 执行层级（第 1 层）。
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
