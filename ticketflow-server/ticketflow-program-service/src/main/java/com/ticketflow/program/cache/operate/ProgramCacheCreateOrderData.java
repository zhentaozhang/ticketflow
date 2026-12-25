package com.ticketflow.program.cache.operate;

import com.ticketflow.program.domain.PurchaseSeat;
import lombok.Data;

import java.util.List;

/**
 * 创建订单 Lua 脚本的返回体。
 * code: 0=成功，其余为节目模块错误码（座位被占/余票不足/价格不符/缓存未就绪等）
 * purchaseSeatList: 成功锁定的座位列表
 */
@Data
public class ProgramCacheCreateOrderData {

    private Integer code;
    
    private List<PurchaseSeat> purchaseSeatList;
}
